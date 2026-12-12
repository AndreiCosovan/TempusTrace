package dev.andreicosovan.tempustrace.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.andreicosovan.tempustrace.data.AppDatabase
import dev.andreicosovan.tempustrace.data.WorkDay
import dev.andreicosovan.tempustrace.sync.api.GoogleAuthRequest
import dev.andreicosovan.tempustrace.sync.api.LogoutRequest
import dev.andreicosovan.tempustrace.sync.api.RefreshRequest
import dev.andreicosovan.tempustrace.sync.auth.AeadCipher
import dev.andreicosovan.tempustrace.sync.auth.AuthRepository
import dev.andreicosovan.tempustrace.sync.auth.AuthResult
import dev.andreicosovan.tempustrace.sync.auth.EncryptedAuthSessionStore
import dev.andreicosovan.tempustrace.sync.auth.EncryptedBlob
import dev.andreicosovan.tempustrace.sync.auth.GoogleIdTokenProvider
import dev.andreicosovan.tempustrace.sync.auth.TokenAuthenticator
import dev.andreicosovan.tempustrace.sync.auth.TokenRefresher
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockWebServer
import org.junit.Before
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AuthRepositoryTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private val session = InMemoryAuthSessionStore()
    private val google = FakeGoogleIdTokenProvider()
    private val triggers = FakeSyncTriggers()
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val syncState = SyncStateStore.from(
        androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            produceFile = { java.io.File(context.cacheDir, "auth-sync-${UUID.randomUUID()}.preferences_pb") }
        )
    )

    @Before
    fun startServer() {
        server.start()
    }

    private val repository by lazy {
        AuthRepository(
            api = testApi(server.url("/").toString(), session),
            sessionStore = session,
            googleIdTokenProvider = google,
            syncTriggers = triggers,
            config = CloudSyncConfig(server.url("/").toString(), "test-client-id"),
            database = database,
            syncStateStore = syncState,
            json = SyncJson.instance
        )
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun signInPostsTheGoogleTokenAndStoresTheSession() = runBlocking {
        server.enqueue(jsonResponse(encode(sampleAuthResponse(email = "person@example.com"))))

        val result = repository.signIn(context)

        assertTrue(result is AuthResult.Success)
        assertEquals(1, google.calls)
        assertEquals(1, triggers.signedIn)
        val request = server.takeRequest()
        assertEquals("/auth/google", request.path)
        val body = SyncJson.instance.decodeFromString<GoogleAuthRequest>(request.body.readUtf8())
        assertEquals("google-id-token", body.idToken)
        assertEquals(session.peekDeviceId(), body.deviceId)
        assertEquals("person@example.com", session.currentSession()?.email)
        assertEquals("access-token", session.peekAccessToken())
        assertEquals("free", session.currentSession()?.plan)
    }

    @Test
    fun signInRefusesToStartWhenTheBuildIsNotConfigured() = runBlocking {
        val unconfigured = AuthRepository(
            api = testApi("http://127.0.0.1/", session),
            sessionStore = session,
            googleIdTokenProvider = google,
            syncTriggers = triggers,
            config = CloudSyncConfig("", ""),
            database = database,
            syncStateStore = syncState,
            json = SyncJson.instance
        )

        val result = unconfigured.signIn(context)

        assertTrue(result is AuthResult.Failure)
        assertTrue((result as AuthResult.Failure).message.contains("API_BASE_URL"))
        assertEquals(0, google.calls)
        assertFalse(session.isSignedIn())
    }

    @Test
    fun logoutClearsTokensAndCursorButKeepsTheDeviceIdAndLocalRows() = runBlocking {
        session.save(sampleAuthResponse())
        val deviceId = session.peekDeviceId()
        syncState.setCursor(42)
        database.workDayDao().insertWorkDay(sampleDay())
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(204))

        val result = repository.signOut()

        assertTrue(result is AuthResult.Success)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/auth/logout", request.path)
        assertNull(request.getHeader("Authorization"))
        val body = SyncJson.instance.decodeFromString<LogoutRequest>(request.body.readUtf8())
        assertEquals("refresh-token", body.refreshToken)
        assertFalse(session.isSignedIn())
        assertEquals(deviceId, session.peekDeviceId())
        assertEquals(0L, syncState.cursor())
        assertEquals(1, database.workDayDao().getDirtyWorkDays().size)
        assertEquals(1, triggers.cancelled)
    }

    @Test
    fun deleteAccountSendsBearerTokenAndCanKeepLocalHistory() = runBlocking {
        session.save(sampleAuthResponse(accessToken = "live-access"))
        syncState.setCursor(7)
        val id = database.workDayDao().insertWorkDay(sampleDay())
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(204))

        val result = repository.deleteAccount(deleteLocalWorkHistory = false)

        assertTrue(result is AuthResult.Success)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/account", request.path)
        assertEquals("Bearer live-access", request.getHeader("Authorization"))
        assertFalse(session.isSignedIn())
        assertEquals(0L, syncState.cursor())
        assertEquals(id, database.workDayDao().getWorkDayById(id)?.id)
        assertEquals(1, triggers.cancelled)
    }

    @Test
    fun deleteAccountCanAlsoRemoveLocalHistory() = runBlocking {
        session.save(sampleAuthResponse())
        database.workDayDao().insertWorkDay(sampleDay())
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(204))

        val result = repository.deleteAccount(deleteLocalWorkHistory = true)

        assertTrue(result is AuthResult.Success)
        assertTrue(database.workDayDao().getDirtyWorkDays().isEmpty())
        assertFalse(session.isSignedIn())
    }

    private fun sampleDay(): WorkDay {
        return WorkDay(
            date = LocalDate.of(2026, 12, 11),
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(17, 0),
            syncId = "day-local",
            updatedAt = 10,
            dirty = true
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TokenRefreshTest {

    private val server = MockWebServer().also { it.start() }
    private val session = InMemoryAuthSessionStore()
    private val api = testApi(server.url("/").toString(), session)

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun expiredAccessTokenIsRefreshedAndTheOriginalCallIsRetried() = runBlocking {
        session.save(sampleAuthResponse(accessToken = "old-access", refreshToken = "old-refresh"))
        val deviceId = session.peekDeviceId()
        server.enqueue(
            jsonResponse("""{"error":"unauthorized"}""", code = 401)
        )
        server.enqueue(
            jsonResponse(
                encode(sampleAuthResponse(accessToken = "new-access", refreshToken = "new-refresh"))
            )
        )
        server.enqueue(emptyPull(cursor = 4))

        val page = api.pull(since = 0, limit = 100)

        assertEquals(4L, page.nextCursor)
        val original = server.takeRequest()
        val refresh = server.takeRequest()
        val retry = server.takeRequest()
        assertEquals("/sync?since=0&limit=100", original.path)
        assertEquals("Bearer old-access", original.getHeader("Authorization"))
        assertEquals("/auth/refresh", refresh.path)
        assertEquals("POST", refresh.method)
        assertNull(refresh.getHeader("Authorization"))
        val refreshBody = SyncJson.instance.decodeFromString<RefreshRequest>(refresh.body.readUtf8())
        assertEquals("old-refresh", refreshBody.refreshToken)
        assertEquals(deviceId, refreshBody.deviceId)
        assertEquals("Bearer new-access", retry.getHeader("Authorization"))
        assertEquals("new-access", session.peekAccessToken())
        assertEquals("new-refresh", session.peekRefreshToken())
    }

    @Test
    fun reusedRefreshTokenClearsTheSession() = runBlocking {
        session.save(sampleAuthResponse())
        val deviceId = session.peekDeviceId()
        server.enqueue(jsonResponse("""{"error":"unauthorized"}""", 401))
        server.enqueue(jsonResponse("""{"error":"refresh_token_reused"}""", 401))

        var failed = false
        try {
            api.pull(0, 100)
        } catch (error: HttpException) {
            failed = error.code() == 401
        }

        assertTrue(failed)
        assertFalse(session.isSignedIn())
        assertNull(session.peekRefreshToken())
        assertEquals(deviceId, session.peekDeviceId())
    }
}

class TokenAuthenticatorSingleFlightTest {

    @Test
    fun concurrent401sShareOneRefresh() {
        val session = InMemoryAuthSessionStore()
        session.save(sampleAuthResponse(accessToken = "old-access", refreshToken = "old-refresh"))
        val calls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val refresher = TokenRefresher { _, _ ->
            calls.incrementAndGet()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            session.save(sampleAuthResponse(accessToken = "new-access", refreshToken = "rotated"))
            "new-access"
        }
        val authenticator = TokenAuthenticator(session, refresher)
        val first = unauthorized("old-access")
        val second = unauthorized("old-access")

        var firstResult: Request? = null
        var secondResult: Request? = null
        val thread1 = thread { firstResult = authenticator.authenticate(null, first) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val thread2 = thread { secondResult = authenticator.authenticate(null, second) }
        Thread.sleep(100)
        assertEquals(1, calls.get())
        release.countDown()
        thread1.join(5_000)
        thread2.join(5_000)

        assertEquals(1, calls.get())
        assertEquals("Bearer new-access", firstResult?.header("Authorization"))
        assertEquals("Bearer new-access", secondResult?.header("Authorization"))
        assertEquals("rotated", session.peekRefreshToken())
    }

    private fun unauthorized(token: String): Response {
        val request = Request.Builder()
            .url("https://api.tempustrace.example/sync?since=0&limit=100")
            .header("Authorization", "Bearer $token")
            .build()
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("Unauthorized")
            .body("""{"error":"unauthorized"}""".toResponseBody("application/json".toMediaType()))
            .build()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EncryptedAuthSessionStoreTest {

    @Test
    fun tokensRoundTripAndAreNotStoredInPlaintext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(EncryptedAuthSessionStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val store = EncryptedAuthSessionStore(context, XorAead())
        val deviceId = store.peekDeviceId()

        store.save(sampleAuthResponse(accessToken = "plain-access-SECRET", refreshToken = "plain-refresh-SECRET"))

        assertEquals("plain-access-SECRET", store.peekAccessToken())
        assertEquals("user@example.com", store.currentSession()?.email)
        val prefs = context.getSharedPreferences(EncryptedAuthSessionStore.PREFS_NAME, Context.MODE_PRIVATE)
        val dumped = prefs.all.values.joinToString()
        assertFalse(dumped.contains("plain-access-SECRET"))
        assertFalse(dumped.contains("plain-refresh-SECRET"))
        assertFalse(dumped.contains("user@example.com"))

        store.clearSession()
        assertFalse(store.isSignedIn())
        assertEquals(deviceId, store.peekDeviceId())
        val reloaded = EncryptedAuthSessionStore(context, XorAead())
        assertEquals(deviceId, reloaded.peekDeviceId())
        assertNull(reloaded.currentSession())
    }
}

private class FakeGoogleIdTokenProvider : GoogleIdTokenProvider {
    var calls = 0
    override suspend fun requestIdToken(context: Context, serverClientId: String): String {
        calls++
        return "google-id-token"
    }
}

private class FakeSyncTriggers : SyncTriggers {
    var signedIn = 0
    var cancelled = 0
    override fun onSignedIn() {
        signedIn++
    }

    override fun onAppLaunch() = Unit

    override fun cancelAll() {
        cancelled++
    }
}

private class XorAead : AeadCipher {
    override fun encrypt(plaintext: ByteArray): EncryptedBlob {
        return EncryptedBlob(iv = ByteArray(12) { 7 }, ciphertext = plaintext.xor())
    }

    override fun decrypt(blob: EncryptedBlob): ByteArray = blob.ciphertext.xor()

    private fun ByteArray.xor(): ByteArray = ByteArray(size) { index ->
        (this[index].toInt() xor 0x5A).toByte()
    }
}
