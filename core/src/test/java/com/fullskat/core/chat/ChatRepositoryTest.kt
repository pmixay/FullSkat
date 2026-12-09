package com.fullskat.core.chat

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.FakeAndroidKeyStore
import com.fullskat.core.db.CoreDatabase
import com.fullskat.core.db.MessageEntity
import com.fullskat.core.net.ApiClient
import com.fullskat.core.net.JsonModels
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.net.Roles
import com.fullskat.core.session.SessionStore
import com.fullskat.core.sync.SyncEngine
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/** "Not sent" means the server never answered the request, and nothing else (see ChatRepository.send). */
@RunWith(RobolectricTestRunner::class)
class ChatRepositoryTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer
    private lateinit var db: CoreDatabase
    private lateinit var chat: ChatRepository
    private val chats = CopyOnWriteArrayList<JSONObject>()

    /** What /v1/chat answers next. */
    @Volatile private var chatResponse: MockResponse = MockResponse.Builder().code(503).body("{}").build()

    @Before fun setUp() = runBlocking {
        FakeAndroidKeyStore.install() // the token is stored encrypted with a Keystore key
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/v1/chat" -> {
                    chats += JSONObject(request.body!!.utf8())
                    chatResponse
                }
                "/v1/sync" -> MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                    .body("""{"dialogs":[],"messages":[],"seq":0,"more":false}""").build()
                else -> MockResponse.Builder().code(404).body("{}").build()
            }
        }
        server.start()
        val api = ApiClient(server.url("").toString().trimEnd('/'))
        db = CoreDatabase.inMemory(app)
        val session = SessionStore(app)
        session.save(
            JsonModels.session(
                JSONObject("""{"token":"tok","server_name":"FullSkat","user":{"id":"u1","name":"u"},"device":{"id":"d1","kind":"phone","name":"P"},"model":"m","models":["m"]}"""),
                firstSetupDefault = false,
            ),
        )
        chat = ChatRepository(api, db, session, SyncEngine(api, db, session))
    }

    @After fun tearDown() {
        server.close()
        db.close()
    }

    private fun sse(body: String) =
        MockResponse.Builder().code(200).addHeader("Content-Type", "text/event-stream").body(body).build()

    private suspend fun send(text: String = "Привет", retryOf: String? = null): Pair<String, Throwable?> {
        var id = ""
        val error = runCatching {
            chat.send("dlg", text, locale = "ru", retryOf = retryOf).toList().forEach { if (it is ChatProgress.Started) id = it.messageId }
        }.exceptionOrNull()
        if (id.isEmpty()) id = db.dao().messages("dlg").first { it.isUser }.id
        return id to error
    }

    @Test fun aResponseWithoutEventsStillMeansTheQuestionArrived() = runBlocking {
        // The model was thinking when the connection dropped: the server has the question and answers it anyway.
        chatResponse = sse(": accepted\n\n: keep-alive\n\n")
        val (id, _) = send()
        assertEquals(MessageStatus.DONE, db.dao().message(id)!!.status)
    }

    @Test fun noResponseMarksTheQuestionNotSent() = runBlocking {
        chatResponse = MockResponse.Builder().code(503).body("""{"error":"unavailable","message":"down"}""").build()
        val (id, error) = send()
        assertNotNull(error)
        assertEquals(MessageStatus.ERROR, db.dao().message(id)!!.status)
        assertNull(db.dao().message(ChatRepository.answerIdFor(id))) // no empty answer left behind
    }

    @Test fun aCopyFromTheServerIsNeverMarkedNotSent() = runBlocking {
        // Sync brought the server's copy (seq > 0) before the failed request gave up: the mark must not undo it.
        val dao = db.dao()
        dao.upsertMessage(MessageEntity("q1", "dlg", Roles.USER, "Привет", 1, status = MessageStatus.DONE, seq = 7))
        dao.upsertMessage(MessageEntity(ChatRepository.answerIdFor("q1"), "dlg", Roles.ASSISTANT, "", 2, status = MessageStatus.STREAMING, seq = 8))
        dao.markUnsent("q1", "timeout")
        dao.deleteLocalOnly(ChatRepository.answerIdFor("q1"))
        assertEquals(MessageStatus.DONE, dao.message("q1")!!.status)
        assertNotNull(dao.message(ChatRepository.answerIdFor("q1")))
    }

    @Test fun aRetrySendsTheSameIdsSoTheServerCanRecogniseIt() = runBlocking {
        chatResponse = MockResponse.Builder().code(503).body("{}").build()
        val (id, _) = send()
        val first = chats.single()
        chatResponse = sse(
            "event: delta\ndata: {\"text\":\"Hi\"}\n\nevent: done\ndata: {\"text\":\"Hi\",\"model\":\"m\",\"thinking\":\"\"}\n\n",
        )
        val (again, error) = send(retryOf = id)
        assertNull(error)
        assertEquals(id, again)
        val second = chats[1]
        assertEquals(first.getJSONObject("message").getString("id"), second.getJSONObject("message").getString("id"))
        assertEquals(first.getJSONObject("message").getLong("created_at"), second.getJSONObject("message").getLong("created_at"))
        assertEquals(ChatRepository.answerIdFor(id), second.getString("answer_id"))
        assertEquals(first.getString("answer_id"), second.getString("answer_id"))
        val messages = db.dao().messages("dlg")
        assertEquals(listOf(MessageStatus.DONE, MessageStatus.DONE), messages.map { it.status })
        assertEquals(1, messages.count { it.isUser })
    }
}
