package com.player2.playerengine.player2api;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.player2api.manager.ConversationManager;

public final class AiConversationFeedback {
   private AiConversationFeedback() {
   }

   // AMCP fork 补丁：这两条是给 Player2 云端 AI 喂"任务进展"的通道。
   // 我们不用那套（也没有账号），而它的队列只在 ConversationManager.injectOnTick 里消化，
   // 那个方法我们短路了 —— 所以这里再塞就只会一直堆着涨内存。直接空掉。
   public static void enqueueInfo(PlayerEngineController mod, String message) {
   }

   public static void deferInfo(PlayerEngineController mod, String message) {
   }
}
