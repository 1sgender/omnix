package com.omnix.assistant.presentation.account

import android.app.PendingIntent
import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.copy.GoogleAccess
import com.omnix.assistant.agent.memory.copy.GoogleAccess.Answer
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.MemoryCopyWorker
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignInViewModelTest {

    private val answers = ArrayDeque<Answer>()
    private val asked = ArrayList<String>()
    private val access = object : GoogleAccess {
        override suspend fun ask(account: String): Answer {
            asked += account
            return answers.removeFirst()
        }
    }
    private val copies = mockk<MemoryCopies>()
    private val window = mockk<PendingIntent>()
    private val context = mockk<Context>()
    private lateinit var vm: SignInViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(MemoryCopyWorker.Companion)
        every { MemoryCopyWorker.saveSoon(any()) } just Runs
        vm = SignInViewModel(context, access, copies)
    }

    @After
    fun tearDown() {
        unmockkObject(MemoryCopyWorker.Companion)
        Dispatchers.resetMain()
    }

    /** Память собирается на Dispatchers.IO, поэтому итог ждём, а не читаем сразу. */
    private fun settled(): SignInState = runBlocking {
        withTimeout(5_000) { vm.state.first { it !is SignInState.Working } }
    }

    @Test
    fun `the first time Google asks, then the memory comes back`() {
        answers += listOf(Answer.Consent(window), Answer.Token("t"))
        coEvery { copies.signIn("me@gmail.com") } returns MemoryCopies.Welcome(facts = 12, messages = 300, unread = 0)

        vm.choose("me@gmail.com")
        assertEquals(SignInState.Asking(window), vm.state.value)
        vm.windowShown()
        vm.answered(allowed = true)

        assertEquals(SignInState.Done(12, 300), settled())
        assertEquals(listOf("me@gmail.com", "me@gmail.com"), asked)
        verify(exactly = 1) { MemoryCopyWorker.saveSoon(context) }
    }

    @Test
    fun `a new person has nothing to remember`() {
        answers += Answer.Token("t")
        coEvery { copies.signIn(any()) } returns MemoryCopies.Welcome(0, 0, 0)

        vm.choose("new@gmail.com")

        assertFalse((settled() as SignInState.Done).remembered)
    }

    @Test
    fun `a closed Google window returns to the button without scolding`() {
        answers += Answer.Consent(window)

        vm.choose("me@gmail.com")
        vm.answered(allowed = false)

        assertEquals(SignInState.Ready(), vm.state.value)
        coVerify(exactly = 0) { copies.signIn(any()) }
    }

    @Test
    fun `Google that asks forever is not asked forever`() {
        answers += listOf(Answer.Consent(window), Answer.Consent(window))

        vm.choose("me@gmail.com")
        vm.answered(allowed = true)

        assertEquals(SignInState.Ready(R.string.omnix_signin_failed), vm.state.value)
    }

    @Test
    fun `each failure says what is wrong`() {
        mapOf(
            Answer.NoConnection to R.string.omnix_signin_offline,
            Answer.NoGoogle to R.string.omnix_signin_no_google,
            Answer.Refused to R.string.omnix_signin_failed
        ).forEach { (answer, problem) ->
            answers += answer
            vm.choose("me@gmail.com")
            assertEquals(SignInState.Ready(problem), vm.state.value)
        }
    }

    @Test
    fun `sign-in does not count until the memory is read`() {
        answers += listOf(Answer.Token("t"), Answer.Token("t"))
        coEvery { copies.signIn(any()) } throws IOException("offline") andThen null

        vm.choose("me@gmail.com")
        assertEquals(SignInState.Ready(R.string.omnix_signin_offline), settled())
        vm.choose("me@gmail.com")
        assertEquals(SignInState.Ready(R.string.omnix_signin_failed), settled())

        verify(exactly = 0) { MemoryCopyWorker.saveSoon(any()) }
    }
}
