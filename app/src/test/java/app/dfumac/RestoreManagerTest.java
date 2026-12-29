package app.dfumac;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** RestoreManager.isStepLine：只有像样的进度行才配覆盖“当前步骤”。 */
public class RestoreManagerTest {

    @Test
    public void acceptsNormalProgressLines() {
        assertTrue(RestoreManager.isStepLine("Preparing filesystem"));
        assertTrue(RestoreManager.isStepLine("Sending filesystem now"));
        assertTrue(RestoreManager.isStepLine("Creating filesystem"));
    }

    @Test
    public void rejectsNoise() {
        assertFalse(RestoreManager.isStepLine(""));
        assertFalse(RestoreManager.isStepLine("[USB] 已连接 /dev/bus/usb/001/002"));
        assertFalse(RestoreManager.isStepLine("DEBUG: verbose line"));
        assertFalse(RestoreManager.isStepLine("warning: something odd"));
        assertFalse(RestoreManager.isStepLine("ERROR: bad"));
        assertFalse(RestoreManager.isStepLine("x".repeat(161)));
    }

    @Test
    public void toleratesWordsInsideProgress() {
        // 只过滤带冒号的告警行，普通词不会误伤
        assertTrue(RestoreManager.isStepLine("Recovered from error state"));
    }
}
