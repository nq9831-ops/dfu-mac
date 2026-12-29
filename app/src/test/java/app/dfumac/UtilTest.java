package app.dfumac;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Util 的纯函数：字节格式化、hex、宽松整数解析。 */
public class UtilTest {

    @Test
    public void fmtHumanReadable() {
        assertEquals("0.0 B", Util.fmt(0));
        assertEquals("1023.0 B", Util.fmt(1023));
        assertEquals("1.0 KB", Util.fmt(1024));
        assertEquals("1.5 KB", Util.fmt(1536));
        assertEquals("1.0 MB", Util.fmt(1024L * 1024));
        assertEquals("2.0 GB", Util.fmt(2L * 1024 * 1024 * 1024));
    }

    @Test
    public void hexLowercase() {
        assertEquals("0bff", Util.hex(new byte[] {0x0b, (byte) 0xff}));
        assertEquals("", Util.hex(new byte[0]));
    }

    @Test
    public void parseLongIsLenient() {
        assertEquals(0, Util.parseLong(null));
        assertEquals(0, Util.parseLong("not a number"));
        assertEquals(42, Util.parseLong("42"));
    }
}
