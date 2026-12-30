package com.pulse.rune.common

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
class ExampleUnitTest {
    @Test
    fun addition_isCorrect() {
        assertEquals(4, 2 + 2)
    }

    @Test
    fun testCoroutineCallback() = runTest {
        val result = runCatching {
            callbackToSuspend<Result<Boolean>> { onSuccess, onError ->
                utility(12, onSuccess, onError)
            }
        }

        assertEquals("Data is not equal to 21", result.exceptionOrNull()?.message)
    }

    fun utility(data: Int, onSuccess: (Result<Boolean>) -> Unit, onError: (e: Exception) -> Unit) {
        if (data == 21) {
            onSuccess(Result.success(true))
        } else {
            onError(RuntimeException("Data is not equal to 21"))
        }
    }
}