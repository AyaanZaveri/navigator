package app.navigator.ui.signin

import app.navigator.core.JellyfinService
import app.navigator.core.QuickConnectCode
import app.navigator.core.QuickConnectError
import app.navigator.core.ResolvedServer
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignInControllerTest {
  private val server = ResolvedServer(url = "https://demo.example", name = "Demo")

  private class FakeBackend(
    var quickConnectEnabled: Boolean = true,
    var signInError: Throwable? = null,
    var initiateError: Throwable? = null,
    val approval: CompletableDeferred<Unit> = CompletableDeferred(),
  ) : SignInBackend {
    val resolved = mutableListOf<String>()
    val signIns = mutableListOf<Triple<String, String, String>>()

    override suspend fun signIn(address: String, username: String, password: String) {
      signIns += Triple(address, username, password)
      signInError?.let { throw it }
    }

    override suspend fun resolveServer(address: String): ResolvedServer {
      resolved += address
      return ResolvedServer(url = "https://$address", name = "Demo")
    }

    override suspend fun isQuickConnectEnabled(server: ResolvedServer) = quickConnectEnabled

    override suspend fun initiateQuickConnect(server: ResolvedServer): QuickConnectCode {
      initiateError?.let { throw it }
      return QuickConnectCode(code = "123456", secret = "s")
    }

    override suspend fun signIn(code: QuickConnectCode, server: ResolvedServer) = approval.await()
  }

  @Test
  fun `an empty address is flagged before the username`() = runTest {
    val backend = FakeBackend()
    val controller = SignInController(backend, backgroundScope)

    assertEquals(SignInController.Field.address, controller.submit(" ", "", "pw"))
    assertEquals(SignInController.Field.address, controller.state.value.missing)
    assertEquals(1, controller.state.value.shakes)

    assertEquals(SignInController.Field.username, controller.submit("demo.example", "  ", "pw"))
    assertEquals(SignInController.Field.username, controller.state.value.missing)
    assertEquals(2, controller.state.value.shakes)
    assertTrue(backend.signIns.isEmpty())
  }

  @Test
  fun `editing the missing field clears its tint and the error`() = runTest {
    val controller = SignInController(FakeBackend(), backgroundScope)
    controller.submit("", "", "")
    controller.edited(SignInController.Field.username)
    assertEquals(SignInController.Field.address, controller.state.value.missing)
    controller.edited(SignInController.Field.address)
    assertNull(controller.state.value.missing)
  }

  @Test
  fun `a successful sign in reports once and stops working`() = runTest {
    val backend = FakeBackend()
    var signedIn = 0
    val controller = SignInController(backend, backgroundScope, onSignedIn = { signedIn++ })

    assertNull(controller.submit("demo.example", "ayaan", "secret"))
    assertTrue(controller.state.value.working)
    runCurrent()

    assertFalse(controller.state.value.working)
    assertEquals(1, signedIn)
    assertEquals(listOf(Triple("demo.example", "ayaan", "secret")), backend.signIns)
  }

  @Test
  fun `a rejected sign in shows the core message`() = runTest {
    val backend = FakeBackend(signInError = JellyfinService.ServiceError.SignInRejected)
    val controller = SignInController(backend, backgroundScope)
    controller.submit("demo.example", "ayaan", "wrong")
    runCurrent()

    assertEquals(SignInError(JellyfinService.ServiceError.SignInRejected.message), controller.state.value.error)
    assertFalse(controller.state.value.working)
  }

  @Test
  fun `an unknown failure falls back to the generic line`() = runTest {
    val controller = SignInController(FakeBackend(signInError = IOException("socket closed")), backgroundScope)
    controller.submit("demo.example", "ayaan", "pw")
    runCurrent()
    assertEquals(SignInError(null), controller.state.value.error)
  }

  @Test
  fun `quick connect is offered after the address settles`() = runTest {
    val backend = FakeBackend()
    val controller = SignInController(backend, backgroundScope)

    controller.addressChanged("demo")
    advanceTimeBy(300)
    controller.addressChanged("demo.example")
    advanceTimeBy(599)
    runCurrent()
    assertNull(controller.state.value.quickConnectServer)

    advanceTimeBy(2)
    runCurrent()
    assertEquals(listOf("demo.example"), backend.resolved)
    assertEquals("https://demo.example", controller.state.value.quickConnectServer?.url)
  }

  @Test
  fun `quick connect stays hidden when the server has it off`() = runTest {
    val controller = SignInController(FakeBackend(quickConnectEnabled = false), backgroundScope)
    controller.addressChanged("demo.example")
    advanceTimeBy(700)
    runCurrent()
    assertNull(controller.state.value.quickConnectServer)
  }

  @Test
  fun `a blank address clears the offer`() = runTest {
    val controller = SignInController(FakeBackend(), backgroundScope)
    controller.addressChanged("demo.example")
    advanceTimeBy(700)
    runCurrent()
    controller.addressChanged("")
    assertNull(controller.state.value.quickConnectServer)
  }

  @Test
  fun `quick connect shows the code and signs in on approval`() = runTest {
    val backend = FakeBackend()
    var signedIn = 0
    val controller = SignInController(backend, backgroundScope, onSignedIn = { signedIn++ })
    controller.addressChanged("demo.example")
    advanceTimeBy(700)
    runCurrent()

    controller.showQuickConnect()
    runCurrent()
    assertTrue(controller.state.value.usingQuickConnect)
    assertEquals("123456", controller.quickConnect.value.code?.code)
    assertEquals(0, signedIn)

    backend.approval.complete(Unit)
    runCurrent()
    assertEquals(1, signedIn)
  }

  @Test
  fun `an expired code offers a new one`() = runTest {
    val backend = FakeBackend(initiateError = QuickConnectError.Expired)
    val controller = SignInController(backend, backgroundScope)
    controller.addressChanged("demo.example")
    advanceTimeBy(700)
    runCurrent()

    controller.showQuickConnect()
    runCurrent()
    assertEquals(SignInError(QuickConnectError.Expired.message), controller.quickConnect.value.error)

    backend.initiateError = null
    controller.retryQuickConnect()
    runCurrent()
    assertNull(controller.quickConnect.value.error)
    assertEquals("123456", controller.quickConnect.value.code?.code)
  }

  @Test
  fun `going back stops polling`() = runTest {
    val backend = FakeBackend()
    var signedIn = 0
    val controller = SignInController(backend, backgroundScope, onSignedIn = { signedIn++ })
    controller.addressChanged("demo.example")
    advanceTimeBy(700)
    runCurrent()
    controller.showQuickConnect()
    runCurrent()

    controller.showPasswordForm()
    backend.approval.complete(Unit)
    runCurrent()
    assertFalse(controller.state.value.usingQuickConnect)
    assertEquals(0, signedIn)
  }

  @Test
  fun `quick connect needs a discovered server`() = runTest {
    val controller = SignInController(FakeBackend(), backgroundScope)
    controller.showQuickConnect()
    assertFalse(controller.state.value.usingQuickConnect)
  }

  @Test
  fun `only core errors carry person-facing text`() {
    assertEquals(QuickConnectError.Unreachable.message, personFacingMessage(QuickConnectError.Unreachable))
    assertEquals(JellyfinService.ServiceError.ServerUnreachable.message, personFacingMessage(JellyfinService.ServiceError.ServerUnreachable))
    assertNull(personFacingMessage(IllegalStateException("HTTP 500 at /Users/AuthenticateByName")))
  }
}
