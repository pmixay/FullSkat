package com.fullskat.core.account

import com.fullskat.core.ServerEndpoint
import com.fullskat.core.net.ApiClient
import com.fullskat.core.net.ApiException
import com.fullskat.core.net.Device
import com.fullskat.core.net.LinkCode
import com.fullskat.core.net.Session
import com.fullskat.core.session.SessionStore
import com.fullskat.core.sync.SyncEngine

/** Sign-up (passcode or linking code), adding a device, devices and the shared session around them. */
class AccountRepository(
    private val api: ApiClient,
    private val session: SessionStore,
    private val sync: SyncEngine,
) {
    /** Creates an account (phone) named with this install's hidden random id. Throws WrongPasscode, Locked, Network... */
    suspend fun register(passcode: String, deviceName: String): Session {
        val s = api.register(passcode, session.installUserId(), session.deviceId(), deviceName, session.deviceKind)
        session.save(s)
        sync.sync()
        return s
    }

    /**
     * Joins the account of the device that showed this linking code (instead of the passcode): its dialogs and
     * preferences sync here. Throws WrongCode, Locked, RateLimited, Network...
     */
    suspend fun signInWithCode(code: String, deviceName: String): Session {
        val s = api.redeemLinkCode(code.filter(Char::isDigit), session.deviceId(), deviceName, session.deviceKind)
        session.save(s)
        sync.sync()
        return s
    }

    /** A linking code with which another device signs in to this account. */
    suspend fun createLinkCode(): LinkCode {
        val token = session.token() ?: throw ApiException.Unauthorized("not signed in")
        return api.createLinkCode(token)
    }

    /**
     * The signed-in phone adds a device (its watch) to the account: the session that device is to use, token
     * included. The phone hands it over itself (Wear OS data layer); afterwards the device talks to the server alone.
     */
    suspend fun addDevice(deviceId: String, deviceName: String, kind: String): Session {
        val token = session.token() ?: throw ApiException.Unauthorized("not signed in")
        return api.addDevice(token, deviceId, deviceName, kind)
    }

    /**
     * This device takes a session another device made for it ([addDevice]) on [endpoint]. Quick, so the other device
     * hears back at once; the caller syncs afterwards.
     */
    suspend fun adopt(endpoint: ServerEndpoint, received: Session, use: (ServerEndpoint) -> Unit) {
        sync.signedOut() // whatever account this device had before, its data goes
        use(endpoint)
        session.save(received)
    }

    /** Reloads who we are and what the server offers (models, providers, efforts); false when offline. */
    suspend fun refresh(): Boolean {
        val token = session.token() ?: return false
        return try {
            session.save(api.me(token))
            true
        } catch (e: ApiException.Unauthorized) {
            sync.signedOut()
            false
        } catch (e: ApiException) {
            false
        }
    }

    suspend fun devices(): List<Device> {
        val token = session.token() ?: return emptyList()
        return api.devices(token)
    }

    suspend fun unlink(deviceId: String) {
        val token = session.token() ?: return
        api.unlink(token, deviceId)
    }

    /** Unlinks this device on the server (best effort) and forgets the account here. */
    suspend fun signOut() {
        val s = session.current()
        val token = s.token
        if (token != null && s.device != null) runCatching { api.unlink(token, s.device.id) }
        sync.signedOut()
    }
}
