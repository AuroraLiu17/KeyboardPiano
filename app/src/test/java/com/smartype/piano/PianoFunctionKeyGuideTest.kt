package com.smartype.piano

import org.junit.Assert.assertEquals
import org.junit.Test

class PianoFunctionKeyGuideTest {
    @Test fun disabledSettingOverridesEarlierPhysicalKeyVerification() {
        for (prompted in listOf(false, true)) {
            assertEquals(FunctionKeyGuideStep.OPEN_SETTINGS,
                functionKeyGuideStep(SmartypeFunctionMode.SYSTEM_SHORTCUTS, verifiedF2 = true, prompted))
        }
    }

    @Test fun enablingInSettingsConfirmsBeforeEntering() {
        assertEquals(FunctionKeyGuideStep.ENTER, functionKeyGuideStep(SmartypeFunctionMode.STANDARD, false, false))
        assertEquals(FunctionKeyGuideStep.STANDARD_READY, functionKeyGuideStep(SmartypeFunctionMode.STANDARD, false, true))
    }

    @Test fun unreadableSettingRequiresPhysicalKeyUnlessPreviouslyVerified() {
        assertEquals(FunctionKeyGuideStep.PRESS_F2, functionKeyGuideStep(SmartypeFunctionMode.UNKNOWN, false, false))
        assertEquals(FunctionKeyGuideStep.PRESS_F2, functionKeyGuideStep(SmartypeFunctionMode.UNKNOWN, false, true))
        assertEquals(FunctionKeyGuideStep.F2_READY, functionKeyGuideStep(SmartypeFunctionMode.UNKNOWN, true, true))
        assertEquals(FunctionKeyGuideStep.ENTER, functionKeyGuideStep(SmartypeFunctionMode.UNKNOWN, true, false))
    }
}
