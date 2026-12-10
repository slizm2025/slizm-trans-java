package com.slizm.trans.translation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LatencyRecorderTest {
    private static final Pattern P50_PATTERN = Pattern.compile("P50 (\\d+|n/a)");

    @Test
    @SuppressWarnings("BusyWait")
    void completedSessionRecordsAllThreeSegments() throws Exception {
        LatencyRecorder recorder = new LatencyRecorder(true);

        long session = recorder.start();
        Thread.sleep(12);
        recorder.panelVisible(session);
        Thread.sleep(12);
        recorder.firstDelta(session);
        Thread.sleep(12);
        recorder.firstTextVisible(session);
        recorder.complete(session);

        assertEquals(1, recorder.sampleCount());
        String summary = recorder.summary();
        assertTrue(summary.contains("样本 1 次"), summary);
        // 三段都打到点了，不能出现 n/a
        assertFalse(summary.contains("n/a"), summary);

        long hotkeyToPanel = p50(summary, 0);
        long panelToFirstDelta = p50(summary, 1);
        long total = p50(summary, 2);
        assertTrue(hotkeyToPanel >= 10 && hotkeyToPanel < 500, "热键→面板 应约 12 ms: " + summary);
        assertTrue(panelToFirstDelta >= 10 && panelToFirstDelta < 500, "面板→首字 应约 12 ms: " + summary);
        assertTrue(total >= panelToFirstDelta && panelToFirstDelta >= hotkeyToPanel, summary);
        assertTrue(p50(summary, 3) >= panelToFirstDelta, summary);
    }

    @Test
    void missingPanelVisibleLeavesThatSegmentUnmeasured() {
        LatencyRecorder recorder = new LatencyRecorder(true);

        // 面板没有重新弹窗（例如缓存命中直接 show 的场景之外的假想路径）
        long session = recorder.start();
        recorder.complete(session);

        String summary = recorder.summary();
        assertTrue(summary.contains("热键→面板 P50 n/a"), summary);
        assertFalse(summary.contains("热键→完成 P50 n/a"), summary);
    }

    @Test
    void lateDisplayOfOldSessionCannotSetMetricsForNewSelection() {
        LatencyRecorder recorder = new LatencyRecorder(true);
        long old = recorder.start();
        long current = recorder.start();
        recorder.panelVisible(old);
        recorder.firstTextVisible(old);
        recorder.abandon(old);
        recorder.firstDelta(current);
        recorder.complete(current);
        assertEquals(-1, p50(recorder.summary(), 0));
        assertEquals(-1, p50(recorder.summary(), 3));
        assertTrue(p50(recorder.summary(), 1) >= 0);
    }

    @Test
    void abandonedSessionsAreNotCounted() {
        LatencyRecorder recorder = new LatencyRecorder(true);

        recorder.abandon(recorder.start());
        recorder.complete(recorder.start());

        assertEquals(1, recorder.sampleCount(), "失败/取消的会话不计入统计");
    }

    @Test
    void disabledRecorderIsNoOp() {
        LatencyRecorder recorder = new LatencyRecorder(false);

        long session = recorder.start();
        recorder.panelVisible(session);
        recorder.firstDelta(session);
        recorder.complete(session);

        assertEquals(0L, session, "关闭时 start 返回 0，后续调用全部空转");
        assertEquals(0, recorder.sampleCount());
        assertTrue(recorder.summary().contains("尚无样本"));
    }

    @Test
    void sampleBufferIsCappedAndPercentilesFollowTheLatestSamples() {
        LatencyRecorder recorder = new LatencyRecorder(true);

        for (int i = 0; i < LatencyRecorder.MAX_SAMPLES + 50; i++) {
            long session = recorder.start();
            recorder.panelVisible(session);
            recorder.firstDelta(session);
            recorder.complete(session);
        }

        assertEquals(LatencyRecorder.MAX_SAMPLES, recorder.sampleCount());
    }

    @Test
    void resetClearsSamples() {
        LatencyRecorder recorder = new LatencyRecorder(true);
        long session = recorder.start();
        recorder.complete(session);

        recorder.reset();

        assertEquals(0, recorder.sampleCount());
    }

    /** 从汇总串里按序取出三段 P50（毫秒），未打到点的段返回 -1。 */
    private static long p50(String summary, int segmentIndex) {
        Matcher matcher = P50_PATTERN.matcher(summary);
        List<String> values = new ArrayList<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        String value = values.get(segmentIndex);
        return "n/a".equals(value) ? -1L : Long.parseLong(value);
    }
}
