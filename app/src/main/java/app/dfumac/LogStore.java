package app.dfumac;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** 有上限的滚动日志缓冲（多线程写入，供 Web UI 增量拉取）。 */
final class LogStore {
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final int max;
    private long seq;

    LogStore(int max) {
        this.max = max;
    }

    synchronized void add(String line) {
        lines.addLast(line);
        seq++;
        while (lines.size() > max) lines.removeFirst();
    }

    synchronized void clear() {
        lines.clear();
    }

    /** 最后一条日志的序号；Web UI 用它判断是否有丢失。 */
    synchronized long seq() {
        return seq;
    }

    /** 返回序号大于 since 的日志行。 */
    synchronized List<String> since(long since) {
        long first = seq - lines.size();
        List<String> out = new ArrayList<>();
        long i = first;
        for (String line : lines) {
            if (i++ >= since) out.add(line);
        }
        return out;
    }
}
