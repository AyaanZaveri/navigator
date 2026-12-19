package app.navigator.ui.settings

import app.navigator.core.QuickConnectError
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthorizeDeviceModelTest {
  @Test
  fun `an incomplete code is refused before any request`() = runTest {
    val sent = mutableListOf<String>()
    val model = AuthorizeDeviceModel({ sent += it }, backgroundScope)
    assertFalse(model.submit("123"))
    assertEquals(AuthorizeDeviceModel.Outcome.Failed(QuickConnectError.IncompleteCode.message), model.state.value.outcome)
    assertTrue(sent.isEmpty())
  }

  @Test
  fun `an approved code clears the field and says so`() = runTest {
    val sent = mutableListOf<String>()
    var cleared = false
    val model = AuthorizeDeviceModel({ sent += it }, backgroundScope)
    assertTrue(model.submit("123 456", onAuthorized = { cleared = true }))
    assertTrue(model.state.value.working)
    runCurrent()
    assertEquals(listOf("123456"), sent)
    assertTrue(cleared)
    assertEquals(AuthorizeDeviceModel.State(outcome = AuthorizeDeviceModel.Outcome.Authorized), model.state.value)
  }

  @Test
  fun `a server error shows its message, others the generic line`() = runTest {
    val model = AuthorizeDeviceModel({ throw QuickConnectError.UnknownCode }, backgroundScope)
    model.submit("123456")
    runCurrent()
    assertEquals(AuthorizeDeviceModel.Outcome.Failed(QuickConnectError.UnknownCode.message), model.state.value.outcome)

    val other = AuthorizeDeviceModel({ throw IOException("reset") }, backgroundScope)
    other.submit("123456")
    runCurrent()
    assertEquals(AuthorizeDeviceModel.Outcome.Failed(null), other.state.value.outcome)
  }

  @Test
  fun `typing again clears the old result`() = runTest {
    val model = AuthorizeDeviceModel({}, backgroundScope)
    model.submit("1")
    model.edited("")
    assertEquals(AuthorizeDeviceModel.Outcome.Failed(QuickConnectError.IncompleteCode.message), model.state.value.outcome)
    model.edited("12")
    assertNull(model.state.value.outcome)
  }
}
