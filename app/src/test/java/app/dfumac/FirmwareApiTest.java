package app.dfumac;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** FirmwareApi 不访问网络的那部分：IPSW 扩展名判断与文件名解析（防目录穿越）。 */
public class FirmwareApiTest {

    @Test
    public void ipswExtensionIsCaseInsensitive() {
        assertTrue(FirmwareApi.isIpsw("iPhone.ipsw"));
        assertTrue(FirmwareApi.isIpsw("Mac.IPSW"));
        assertTrue(FirmwareApi.isIpsw("Mixed.Ipsw"));
        assertFalse(FirmwareApi.isIpsw("archive.zip"));
        assertFalse(FirmwareApi.isIpsw("ipsw"));
        assertFalse(FirmwareApi.isIpsw(null));
    }

    @Test
    public void resolveOnlyAcceptsExistingIpswInsideDir() throws IOException {
        File dir = Files.createTempDirectory("dfumac-ipsw-test").toFile();
        try {
            File good = new File(dir, "macOS.ipsw");
            assertTrue(good.createNewFile());
            File other = new File(dir, "readme.txt");
            assertTrue(other.createNewFile());

            FirmwareApi api = new FirmwareApi(dir);
            assertEquals(good.getCanonicalFile(), api.resolve("macOS.ipsw").getCanonicalFile());
            // 目录穿越被拉回本目录（取 basename）且非 .ipsw / 不存在都拒绝
            assertThrows(IOException.class, () -> api.resolve("../evil.ipsw"));
            assertThrows(IOException.class, () -> api.resolve("readme.txt"));
            assertThrows(IOException.class, () -> api.resolve("missing.ipsw"));
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test
    public void firmwaresRejectsMalformedIdentifierBeforeAnyNetworkCall() {
        FirmwareApi api = new FirmwareApi(new File(System.getProperty("java.io.tmpdir"), "dfumac-ipsw-test"));
        assertThrows(IllegalArgumentException.class, () -> api.firmwares("not an id"));
        assertThrows(IllegalArgumentException.class, () -> api.firmwares("../Mac17,5"));
        assertThrows(IllegalArgumentException.class, () -> api.firmwares(null));
    }
}
