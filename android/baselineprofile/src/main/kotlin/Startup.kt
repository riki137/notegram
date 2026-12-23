package io.github.riki137.notessimo.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test

private const val APP = "io.github.riki137.notessimo"

/** Records which code runs while opening the app, so that it is compiled ahead of time. Sign in on the device first. */
class ProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(APP, includeInStartupProfile = true) {
        // An animated picture on the screen would otherwise never count as idle.
        Configurator.getInstance().waitForIdleTimeout = 0
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.scrollable(true)), 3000)
        device.findObject(By.scrollable(true))?.apply {
            fling(Direction.UP)
            fling(Direction.DOWN)
        }
    }
}

/** Cold start as the user gets it. Only numbers from a real phone mean anything. */
class StartupBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test
    fun coldStart() = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = { pressHome() },
    ) { startActivityAndWait() }
}
