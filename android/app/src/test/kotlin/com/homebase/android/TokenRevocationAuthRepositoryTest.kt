package com.homebase.android

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.homebase.android.data.api.HomeBaseApi
import com.homebase.android.data.model.TokenResponse
import com.homebase.android.data.repository.AuthRepository
import com.homebase.android.data.repository.AuthState
import com.homebase.android.testutil.leakSafeScope
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.nio.file.Files
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

/**
 * #654 on the client: a password change swaps in the fresh token the backend returns (the old one is
 * revoked), and „Überall abmelden" signs this device out — also when its token was already revoked
 * (401) — but not on any other failure. Same off-emulator construction as [SessionExpiryAuthRepositoryTest].
 */
class TokenRevocationAuthRepositoryTest {

    private val prefs = mockk<SharedPreferences>(relaxed = true)
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true)
    private val api = mockk<HomeBaseApi>(relaxed = true)
    private val repoScope = leakSafeScope()

    @Before
    fun mockKeystore() {
        every { prefs.edit() } returns editor
        every { editor.remove(any()) } returns editor
        every { editor.putString(any(), any()) } returns editor
        mockkConstructor(MasterKey.Builder::class)
        every { anyConstructed<MasterKey.Builder>().setKeyScheme(any()) } answers { self as MasterKey.Builder }
        every { anyConstructed<MasterKey.Builder>().build() } returns mockk(relaxed = true)
        mockkStatic(EncryptedSharedPreferences::class)
        every {
            EncryptedSharedPreferences.create(
                any<Context>(),
                any<String>(),
                any<MasterKey>(),
                any<EncryptedSharedPreferences.PrefKeyEncryptionScheme>(),
                any<EncryptedSharedPreferences.PrefValueEncryptionScheme>(),
            )
        } returns prefs
    }

    @After
    fun unmock() {
        repoScope.cancel()
        unmockkAll()
    }

    private val tokenChanges = mutableListOf<String?>()

    private suspend fun signedIn(): AuthRepository {
        every { prefs.getString(any(), any()) } returns "old-token"
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns Files.createTempDirectory("homebase-test").toFile()
        val repo = AuthRepository(context, api = api, scope = repoScope, onTokenChange = { tokenChanges += it })
        withTimeout(5_000) { repo.state.first { it is AuthState.LoggedIn } }
        tokenChanges.clear()
        return repo
    }

    private fun http(code: Int) = HttpException(Response.error<Unit>(code, "".toResponseBody()))

    @Test
    fun `password change stores and activates the fresh token`() = runBlocking {
        coEvery { api.changePassword(any()) } returns TokenResponse("fresh-token")
        val repo = signedIn()

        assertTrue(repo.changePassword("alt", "neu-passwort").isSuccess)

        verify { editor.putString(any(), "fresh-token") }
        assertEquals(listOf<String?>("fresh-token"), tokenChanges)
        assertEquals(AuthState.LoggedIn("fresh-token"), repo.state.value)
    }

    @Test
    fun `logoutAll signs this device out on success`() = runBlocking {
        coEvery { api.logoutAll() } returns Unit
        val repo = signedIn()

        assertTrue(repo.logoutAll().isSuccess)
        assertEquals(AuthState.LoggedOut, repo.state.value)
        assertEquals(listOf<String?>(null), tokenChanges)
    }

    @Test
    fun `logoutAll with an already revoked token (401) still signs out`() = runBlocking {
        coEvery { api.logoutAll() } throws http(401)
        val repo = signedIn()

        assertTrue(repo.logoutAll().isSuccess)
        assertEquals(AuthState.LoggedOut, repo.state.value)
    }

    @Test
    fun `logoutAll keeps the session on a server error`() = runBlocking {
        coEvery { api.logoutAll() } throws http(500)
        val repo = signedIn()

        assertTrue(repo.logoutAll().isFailure)
        assertTrue(repo.state.value is AuthState.LoggedIn)
    }

    @Test
    fun `a late 401 for the replaced token does not log out the fresh session (#673 review)`() = runBlocking {
        coEvery { api.changePassword(any()) } returns TokenResponse("fresh-token")
        val repo = signedIn()
        repo.changePassword("alt", "neu-passwort")

        repo.onUnauthorized("old-token")
        Thread.sleep(300) // the guard runs on repoScope; give a wrongful logout time to happen
        assertEquals(AuthState.LoggedIn("fresh-token"), repo.state.value)

        // a 401 for the live token still signs out
        repo.onUnauthorized("fresh-token")
        withTimeout(5_000) { repo.state.first { it is AuthState.LoggedOut } }
        Unit
    }
}
