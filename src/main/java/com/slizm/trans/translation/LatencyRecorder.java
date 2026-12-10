package com.slizm.trans.translation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 从翻译触发点分别测量面板可见、网络首包、首字布局和最终译文布局的耗时。
 *
 * 缓存和本地回显没有网络首包；快速响应的首包也可能先于面板出现。
 *
 * <p>网络回调记录首包，面板在布局脉冲中记录首字及完成。所有事件携带原会话编号。
 *
 * <p>每次采样写一条 INFO 日志，每 {@value #SUMMARY_EVERY} 次追加一段 P50/P90 汇总，
 * 便于直接对着日志做改造前后对照。置 {@code -Dslizm.trans.latency.enabled=false} 可完全关闭。
 */
public final class LatencyRecorder {
    private static final Logger log = LoggerFactory.getLogger(LatencyRecorder.class);
    public static final String ENABLED_PROPERTY = "slizm.trans.latency.enabled";

    static final int MAX_SAMPLES = 200;
    static final int SUMMARY_EVERY = 20;

    private static final LatencyRecorder INSTANCE = new LatencyRecorder(readEnabled());

    private final boolean enabled;
    private final AtomicLong sequence = new AtomicLong();
    private final ConcurrentHashMap<Long, Session> sessions = new ConcurrentHashMap<>();
    private final ArrayDeque<long[]> samples = new ArrayDeque<>();

    public static LatencyRecorder get() {
        return INSTANCE;
    }

    LatencyRecorder(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 开始一次采样（热键触发点）。
     *
     * @return 会话 id；返回 0 表示埋点已关闭，后续调用全部是空操作。
     */
    public long start() {
        if (!enabled) {
            return 0L;
        }
        long id = sequence.incrementAndGet();
        sessions.put(id, new Session(System.nanoTime()));
        return id;
    }

    /** 同一次会话里重复调用无副作用：只认第一次真正可见的时刻。 */
    public void panelVisible(long session) {
        if (!enabled) {
            return;
        }
        markVisible(session);
    }

    /** 收到第一个增量（首 token）。 */
    public void firstDelta(long session) {
        if (!enabled || session == 0L) {
            return;
        }
        Session target = sessions.get(session);
        if (target != null) {
            target.firstDeltaNanos.compareAndSet(0L, System.nanoTime());
        }
    }

    public void firstTextVisible(long session) {
        Session target = sessions.get(session);
        if (target != null) {
            target.firstTextNanos.compareAndSet(0L, System.nanoTime());
        }
    }

    /** 正常收尾：记录样本并打日志。 */
    public void complete(long session) {
        finish(session, true);
    }

    /** 失败/取消/无结果：丢弃这次会话，不计入统计（统计只反映成功路径的体感）。 */
    public void abandon(long session) {
        finish(session, false);
    }

    public int sampleCount() {
        synchronized (samples) {
            return samples.size();
        }
    }

    public void reset() {
        synchronized (samples) {
            samples.clear();
        }
    }

    /**
     * 各指标的中位数与 P90（毫秒）。缺少观测的指标显示 {@code n/a}——
     * 例如面板在本次会话中并未重新弹窗。
     */
    public String summary() {
        List<long[]> snapshot;
        synchronized (samples) {
            snapshot = new ArrayList<>(samples);
        }
        if (snapshot.isEmpty()) {
            return "尚无样本";
        }
        return "样本 " + snapshot.size() + " 次 | 热键→面板 P50 " + percentile(snapshot, 0, 50)
                + " / P90 " + percentile(snapshot, 0, 90)
                + " ms | 热键→首包 P50 " + percentile(snapshot, 1, 50)
                + " / P90 " + percentile(snapshot, 1, 90)
                + " ms | 热键→完成 P50 " + percentile(snapshot, 2, 50)
                + " / P90 " + percentile(snapshot, 2, 90)
                + " ms | 热键→首字上屏 P50 " + percentile(snapshot, 3, 50)
                + " / P90 " + percentile(snapshot, 3, 90) + " ms";
    }

    private void markVisible(long session) {
        if (session == 0L) {
            return;
        }
        Session target = sessions.get(session);
        if (target != null) {
            target.panelVisibleNanos.compareAndSet(0L, System.nanoTime());
        }
    }

    private void finish(long session, boolean succeeded) {
        if (!enabled || session == 0L) {
            return;
        }
        Session target = sessions.remove(session);
        if (target == null) {
            return;
        }
        if (!succeeded) {
            return;
        }
        long end = System.nanoTime();
        long[] sample = new long[]{
                millis(target.startNanos, target.panelVisibleNanos.get()),
                millis(target.startNanos, target.firstDeltaNanos.get()),
                millis(target.startNanos, end),
                millis(target.startNanos, target.firstTextNanos.get())};
        int total;
        synchronized (samples) {
            samples.addLast(sample);
            if (samples.size() > MAX_SAMPLES) {
                samples.removeFirst();
            }
            total = samples.size();
        }
        // describe 已经带上了单位，格式串里不要再写 ms
        log.info("翻译耗时采样 #{}: 热键→面板 {}, 热键→首包 {}, 热键→首字上屏 {}, 热键→完成 {}",
                session, describe(sample[0]), describe(sample[1]), describe(sample[3]), describe(sample[2]));
        if (total % SUMMARY_EVERY == 0) {
            log.info("翻译耗时统计: {}", summary());
        }
    }

    /**
     * 计算一段耗时（毫秒）。任一端没打到点就返回 -1——
     * 拿完成时刻去冒充"面板可见"会造出一个看着很合理、实际毫无意义的数字。
     */
    private static long millis(long from, long to) {
        if (from == 0L || to == 0L) {
            return -1L;
        }
        return Math.max(0L, (to - from) / 1_000_000L);
    }

    private static String percentile(List<long[]> samples, int segment, int pct) {
        List<Long> values = new ArrayList<>(samples.size());
        for (long[] sample : samples) {
            if (sample[segment] >= 0) {
                values.add(sample[segment]);
            }
        }
        if (values.isEmpty()) {
            return "n/a";
        }
        values.sort(null);
        int index = (int) Math.ceil(pct / 100.0 * values.size()) - 1;
        return String.valueOf(values.get(Math.max(0, Math.min(values.size() - 1, index))));
    }

    private static String describe(long millis) {
        return millis < 0 ? "n/a" : millis + " ms";
    }

    private static boolean readEnabled() {
        String value = System.getProperty(ENABLED_PROPERTY);
        return value == null || value.isBlank() || !"false".equalsIgnoreCase(value.trim());
    }

    /** 0 表示尚未打到点。 */
    private static final class Session {
        final long startNanos;
        final AtomicLong panelVisibleNanos = new AtomicLong();
        final AtomicLong firstDeltaNanos = new AtomicLong();
        final AtomicLong firstTextNanos = new AtomicLong();

        Session(long startNanos) {
            this.startNanos = startNanos;
        }
    }
}
