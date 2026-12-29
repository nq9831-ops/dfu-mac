package app.dfumac;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** LogStore：环形上限、seq 序号、since 增量、时间戳补齐。 */
public class LogStoreTest {

    @Test
    public void addsTimestampWhenMissing() {
        LogStore log = new LogStore(10);
        log.add("hello");
        log.add("12:34:56 from native");
        List<String> lines = log.since(0);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).matches("^\\d{2}:\\d{2}:\\d{2}\\.\\d{3} hello$"));
        assertEquals("12:34:56 from native", lines.get(1));
    }

    @Test
    public void keepsOnlyLastMaxLines() {
        LogStore log = new LogStore(3);
        for (int i = 0; i < 4; i++) log.add("line" + i);
        assertEquals(4, log.seq());
        assertEquals(3, log.since(0).size());
        assertTrue(log.since(0).get(0).endsWith("line1"));
    }

    @Test
    public void sinceReturnsOnlyNewLines() {
        LogStore log = new LogStore(10);
        log.add("a");
        log.add("b");
        assertEquals(2, log.since(0).size());
        List<String> fresh = log.since(2);
        assertTrue(fresh.isEmpty());
        log.add("c");
        List<String> one = log.since(2);
        assertEquals(1, one.size());
        assertTrue(one.get(0).endsWith("c"));
    }

    @Test
    public void clearEmptiesLinesButKeepsSeq() {
        LogStore log = new LogStore(10);
        log.add("a");
        long before = log.seq();
        log.clear();
        assertEquals(before, log.seq());
        assertTrue(log.since(0).isEmpty());
    }
}
