package com.openmipo.hub.core

/**
 * AUTO-GENERATED from `openmipo/locales/` JSON files by `openmipo/scripts/sync_locales.py`.
 * Do NOT edit directly — update the JSON files under `openmipo/locales/` and re-run the sync script.
 * Strictly pure Kotlin (zero `android.*` imports).
 */
internal object GeneratedAlertTemplates {

    val supportedLanguages: List<String> = listOf("en", "zh")

    fun forNormalizedLanguage(code: String): AlertCopyTemplates = when (code) {
        "zh" -> AlertCopyTemplates(
            fallConfirmedTitle = "毛毛提醒 · 请看看{home}（{room}）",
            fallConfirmedBody = "毛毛在{room}发现家人可能摔倒了，自动复核也建议您立刻确认（把握度 {ai_confidence}：{ai_reason}）。请看看附带的 3 张照片并尽快联系或确认一下。",
            fallProlongedOverrideTitle = "毛毛安全确认 · 请看看{home}（{room}）",
            fallProlongedOverrideBody = "自动复核起初觉得不像摔倒（{ai_confidence}：“{ai_reason}”）。但毛毛发现家人在沙发/床铺以外的地方已经停在地面超过 {down_duration_minutes} 分钟还没起身。担心偶尔看走眼耽误事，还是把这 3 张新照片发给您亲自确认一眼；如果这里平时常休息，可以在 Web Admin 的「画面与休息区」里划成休息区。",
            fallFailOpenTitle = "毛毛提醒 · 请确认{home}（{room}）",
            fallFailOpenBody = "毛毛在{room}发现家人停留地面超过 10 秒。刚才自动照片复核一时没连上，为确保家人安全，我们直接把这 3 张照片发给您亲自确认。",
            fallDirectTitle = "毛毛提醒 · 请看看{home}（{room}）",
            fallDirectBody = "毛毛在{room}发现家人停留地面超过 10 秒，请查看附带的 3 张照片并确认一下家人是否安好。",
            manualSosTitle = "紧急求助 · {home}按下了求助按钮",
            manualSosBody = "{home}的家人刚刚在大时钟界面按下了求助按钮，请立刻打电话或上门看看情况！",
        )
        else -> AlertCopyTemplates(
            fallConfirmedTitle = "Mipo Alert — {home} ({room})",
            fallConfirmedBody = "Mipo noticed a possible fall in {room} and automatic review recommends checking in ({ai_confidence}: {ai_reason}). Please look at the 3 attached photos and confirm when you can.",
            fallProlongedOverrideTitle = "Mipo Safety Check — {home} ({room})",
            fallProlongedOverrideBody = "Automatic review initially thought this was not a fall ({ai_confidence}: \"{ai_reason}\"). However, Mipo noticed your loved one stayed down outside the resting area for over {down_duration_minutes} minutes without getting back up. Out of caution, we sent these 3 fresh photos so you can check with your own eyes. (Tip: if this is a normal resting spot, you can mark it as a Rest Zone in Web Admin → Live View & Rest Zones.)",
            fallFailOpenTitle = "Mipo Safety Alert — {home} ({room})",
            fallFailOpenBody = "Mipo noticed someone stayed down in {room}. Automatic photo review couldn't connect in time, so we sent these 3 photos right away to keep your family safe.",
            fallDirectTitle = "Mipo Alert — {home} ({room})",
            fallDirectBody = "Mipo noticed someone stayed down in {room}. Please review the 3 attached photos and check in.",
            manualSosTitle = "URGENT HELP — {home} Pressed SOS",
            manualSosBody = "Someone at {home} pressed the help button on the clock screen. Please call or check in right away.",
        )
    }
}
