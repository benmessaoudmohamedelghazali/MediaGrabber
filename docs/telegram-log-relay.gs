/**
 * Media Grabber — Serverless Google Apps Script -> Telegram + Google Sheet Log Relay
 *
 * Setup:
 * 1. Create a Google Sheet -> Extensions -> Apps Script -> paste this code.
 * 2. Project Settings -> Script Properties -> add:
 *      TELEGRAM_BOT_TOKEN = <token from @BotFather>
 *      TELEGRAM_CHAT_ID   = <your numeric chat ID from @userinfobot>
 * 3. Deploy -> New deployment -> Web app:
 *      Execute as: Me
 *      Who has access: Anyone
 * 4. Copy the Web app URL into GitHub Secret SUPPORT_PROPERTIES as:
 *      LOG_WEBHOOK_URL=https://script.google.com/macros/s/.../exec
 */
function doPost(e) {
  try {
    var data = JSON.parse(e.postData.contents || "{}");
    var sheet = SpreadsheetApp.getActiveSpreadsheet().getActiveSheet();
    if (sheet.getLastRow() === 0) {
      sheet.appendRow(["Timestamp", "App Version", "Device", "Android", "Note", "Log"]);
    }
    sheet.appendRow([
      new Date().toISOString(),
      data.app_version || "",
      data.device || "",
      data.android || "",
      data.note || "",
      data.log || ""
    ]);

    var props = PropertiesService.getScriptProperties();
    var token = props.getProperty("TELEGRAM_BOT_TOKEN");
    var chatId = props.getProperty("TELEGRAM_CHAT_ID");
    if (token && chatId) {
      var text =
        "📱 *Media Grabber Log Report*\n" +
        "*Version:* " + (data.app_version || "?") + "\n" +
        "*Device:* " + (data.device || "?") + "\n" +
        "*OS:* " + (data.android || "?") + "\n" +
        (data.note ? "*Note:* " + data.note + "\n" : "") +
        "\n```\n" + (data.log || "").slice(-2500) + "\n```";

      UrlFetchApp.fetch("https://api.telegram.org/bot" + token + "/sendMessage", {
        method: "post",
        contentType: "application/json",
        payload: JSON.stringify({
          chat_id: chatId,
          text: text,
          parse_mode: "Markdown"
        }),
        muteHttpExceptions: true
      });
    }
    return ContentService.createTextOutput(JSON.stringify({ ok: true }))
      .setMimeType(ContentService.MimeType.JSON);
  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({ ok: false, error: String(err) }))
      .setMimeType(ContentService.MimeType.JSON);
  }
}
