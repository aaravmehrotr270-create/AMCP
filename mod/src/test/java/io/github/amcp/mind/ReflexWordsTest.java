package io.github.amcp.mind;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * vx1 §10.3 acceptance: a 40-line word table, not a regex maze. Each row is
 * one owner utterance and the reflex it must (or must not) fire.
 */
final class ReflexWordsTest {

    private static final Object[][] TABLE = {
            {"先别停下，帮我把这棵砍了", null},
            {"等一下我们去看日落", null},
            {"stopwatch 在哪", null},
            {"停下", ReflexWords.Action.STOP},
            {"STOP", ReflexWords.Action.STOP},
            {"住手！", ReflexWords.Action.STOP},
            {"跟着我走", ReflexWords.Action.FOLLOW},
            {"过来一下", ReflexWords.Action.FOLLOW},
            {"等一下", ReflexWords.Action.WAIT},
            {"别动", ReflexWords.Action.WAIT},
            {"停止", ReflexWords.Action.STOP},
            {"别停下", null},
            {"不要停下", null},
            {"别停止", null},
            {"不要停止", null},
            {"不要住手", null},
            {"别住手", null},
            {"停不下来", null},
            {"等一下我看看", null},
            {"等一下就好", null},
            {"等一下再说", null},
            {"跟着我说谢谢", null},
            {"跟着我说话", null},
            {"跟着我念", null},
            {"stop sign ahead", null},
            {"come true", null},
            {"follow up later", null},
            {"wait for me", null},
            {"别动手", null},
            {"马上停下", ReflexWords.Action.STOP},
            {"住手吧", ReflexWords.Action.STOP},
            {"stopstop", null},
            {"先 stop 一下", ReflexWords.Action.STOP},
            {"stop it", ReflexWords.Action.STOP},
            {"please come here", ReflexWords.Action.FOLLOW},
            {"Follow me", ReflexWords.Action.FOLLOW},
            {"WAIT", ReflexWords.Action.WAIT},
            {"你过来吗", ReflexWords.Action.FOLLOW},
            {"别动啊", ReflexWords.Action.WAIT},
            {"今天天气真好", null},
    };

    @Test
    void fortyLineWordTable() {
        assertEquals(40, TABLE.length, "the table must stay at 40 rows");
        for (Object[] row : TABLE) {
            String text = (String) row[0];
            ReflexWords.Action expected = (ReflexWords.Action) row[1];
            assertEquals(expected, ReflexWords.match(text),
                    "reflex mismatch for \"" + text + "\"");
        }
    }

    @Test
    void botNameIsAWakeNotACommand() {
        assertEquals(null, ReflexWords.match("小鲸你好"));
        assertEquals(true, ReflexWords.isWake("小鲸，过来", "小鲸"));
        assertEquals(false, ReflexWords.isWake("你好", "小鲸"));
    }

    @Test
    void enumerativeDengDengAndLongQuestionsDoNotFireWaitReflex() {
        assertEquals(null, ReflexWords.match("你有哪些体验不好，比如工具优化，信息获取，路径等等，你希望怎么改"));
        assertEquals(null, ReflexWords.match("比如工具、信息获取、路径等等"));
        assertEquals(null, ReflexWords.match("我们需要木材、石头、铁矿等等，先去挖矿吧"));
        assertEquals(ReflexWords.Action.WAIT, ReflexWords.match("等等"));
        assertEquals(ReflexWords.Action.WAIT, ReflexWords.match("先等等"));
        assertEquals(ReflexWords.Action.WAIT, ReflexWords.match("等等我"));
        assertEquals(ReflexWords.Action.WAIT, ReflexWords.match("等等啊！"));
        assertEquals(ReflexWords.Action.WAIT, ReflexWords.match("小鲸，等等"));
    }
}
