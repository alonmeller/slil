package com.alonmeller.slil.ui;

import java.util.HashMap;
import java.util.Map;

/** Every sentence the app shows outside the panel itself, in English and Hebrew. */
public final class Strings {
    private static final Map<String, String[]> T = new HashMap<>();
    /** True to answer in Hebrew. */
    public static volatile boolean hebrew;

    private Strings() {}

    private static void put(String key, String en, String he) { T.put(key, new String[] {en, he}); }

    public static String get(String key) {
        String[] v = T.get(key);
        if (v == null) return key;
        return hebrew ? v[1] : v[0];
    }

    public static String get(String key, Object... args) { return String.format(get(key), args); }

    static {
        // Short messages
        put("monitor_needs_phones", "Monitoring works with headphones only (otherwise it would howl).", "ההאזנה לכניסה פועלת רק עם אוזניות (אחרת ייווצר פידבק).");
        put("layer_on", "Layer mode: new recordings are added to what is on the track.", "מצב שכבות: הקלטה חדשה מתווספת למה שכבר בערוץ.");
        put("layer_off", "Replace mode: new recordings replace what is on the track.", "מצב החלפה: הקלטה חדשה מחליפה את מה שבערוץ.");
        put("marks_cleared", "Marks A and B cleared.", "הסימנים A ו-B נמחקו.");
        put("marks_set", "Marks A and B set here. Drag them on the ruler.", "הסימנים A ו-B הוצבו כאן. אפשר לגרור אותם על הסרגל.");
        put("b_after_a", "B must come after A.", "הסימן B חייב לבוא אחרי A.");
        put("err_arm", "Arm a track first: tap its REC button.", "קודם בוחרים ערוץ להקלטה: הקש על כפתור REC של הערוץ.");
        put("err_noinput", "No microphone or input is available.", "אין מיקרופון או כניסה זמינה.");
        put("err_full", "Recording stopped: the phone's storage is almost full.", "ההקלטה נעצרה: האחסון בטלפון כמעט מלא.");
        put("err_disk", "Recording stopped: could not write to storage.", "ההקלטה נעצרה: הכתיבה לאחסון נכשלה.");
        put("err_overrun", "The phone could not keep up for a moment; a bit of the take may be missing.", "הטלפון לא עמד בקצב לרגע; ייתכן שחסר קטע קטן מהטייק.");
        put("err_internal", "Something went wrong while recording.", "משהו השתבש בזמן ההקלטה.");
        put("err_busy", "Stop the tape first.", "קודם עוצרים את הטייפ.");
        put("mic_denied", "Without microphone permission the app can play but not record.", "בלי הרשאת מיקרופון אפשר לנגן אבל לא להקליט.");
        put("speaker_hint", "Tip: use headphones while recording, so the other tracks don't leak into the microphone.", "טיפ: כדאי להקליט עם אוזניות, כדי ששאר הערוצים לא יזלגו למיקרופון.");
        put("nothing_to_export", "There is nothing recorded yet.", "עדיין לא הוקלט דבר.");
        put("saved_to", "Saved to %s", "נשמר אל %s");
        put("failed", "That did not work: %s", "הפעולה נכשלה: %s");
        put("done", "Done", "בוצע");
        put("undone", "Undone: %s", "בוטל: %s");
        put("redone", "Redone: %s", "שוחזר: %s");
        put("working", "Working…", "עובד…");

        // Buttons
        put("ok", "OK", "אישור");
        put("cancel", "Cancel", "ביטול");
        put("close", "Close", "סגירה");
        put("delete", "Delete", "מחיקה");
        put("share", "Share", "שיתוף");
        put("save", "Save to phone", "שמירה בטלפון");

        // Kinds of undoable actions
        put("kind_1", "recording", "הקלטה");
        put("kind_2", "clear track", "ניקוי ערוץ");
        put("kind_3", "merge", "מיזוג");
        put("kind_4", "import", "ייבוא");
        put("kind_5", "reverse", "היפוך");
        put("kind_6", "erase", "מחיקת קטע");
        put("kind_7", "cut", "חיתוך");
        put("kind_8", "trim", "השארת הקטע");
        put("kind_9", "duplicate", "הכפלה");
        put("kind_10", "insert silence", "הוספת שקט");
        put("kind_11", "split", "פיצול");
        put("kind_12", "join", "איחוד");
        put("kind_13", "effect", "אפקט");
        put("kind_14", "paste", "הדבקה");
        put("kind_15", "fade", "פייד");
        put("kind_16", "move", "הזזה");
        put("kind_17", "repeat", "חזרות");
        put("kind_18", "delete region", "מחיקת קטע");

        // Editing between the marks
        put("menu_edit", "Edit between A and B…", "עריכה בין A ל-B…");
        put("edit_title", "Edit  A \u2192 B", "עריכה  A \u2192 B");
        put("edit_title_track", "Edit track %d  A \u2192 B", "עריכת ערוץ %d  A \u2192 B");
        put("edit_cut", "Cut it out and close the gap", "חיתוך הקטע וסגירת הרווח");
        put("edit_erase", "Silence it, keep the timing", "השתקת הקטע, בלי להזיז כלום");
        put("edit_trim", "Keep only this stretch", "השארת הקטע הזה בלבד");
        put("edit_duplicate", "Repeat it once more", "הכפלת הקטע");
        put("edit_insert", "Insert silence of the same length", "הוספת שקט באורך הקטע");
        put("edit_only_track", "Only track %d", "רק ערוץ %d");
        put("edit_one_note", "On this track alone. The other three keep their timing.", "על הערוץ הזה בלבד. שלושת האחרים לא זזים.");
        put("edit_all_note", "On all four tracks at once, so they stay in step.", "על ארבעת הערוצים יחד, כדי שיישארו מסונכרנים.");
        // Regions
        put("region_title", "Track %d \u00B7 region %d of %d", "ערוץ %d \u00B7 קטע %d מתוך %d");
        put("region_span", "%s \u2013 %s   (%s)", "%s \u2013 %s   (%s)");
        put("region_empty", "This track has nothing on it yet.", "אין עדיין שום דבר בערוץ הזה.");
        put("region_mark", "Put A and B around it", "סימון A ו-B סביב הקטע");
        put("region_play", "Play from its start", "ניגון מתחילת הקטע");
        put("region_split", "Split here", "פיצול כאן");
        put("region_join", "Join to the next region", "איחוד עם הקטע הבא");
        put("region_fade_in", "Fade in\u2026", "פתיחה הדרגתית (fade in)\u2026");
        put("region_fade_out", "Fade out\u2026", "סגירה הדרגתית (fade out)\u2026");
        put("region_fade_clear", "Take the fades off", "ביטול הפייד");
        put("region_fade_shape", "Fade shape\u2026", "צורת הפייד\u2026");
        put("shape_title", "How the fade rises", "איך הפייד עולה");
        put("shape_early", "Comes up at once", "עולה מיד");
        put("shape_soft", "Comes up early", "עולה מוקדם");
        put("shape_even", "Even (the usual)", "אחיד (הרגיל)");
        put("shape_late", "Holds back", "מתאפק");
        put("shape_very_late", "Arrives late", "מגיע מאוחר");
        put("shape_hint", "Dragging a fade handle up or down bends it too.", "אפשר גם לגרור את ידית הפייד למעלה ולמטה כדי לכופף אותה.");
        put("region_gain", "Level\u2026", "עוצמה\u2026");
        put("region_normalize", "Normalise", "נרמול");
        put("region_reverse", "Reverse", "היפוך");
        put("region_delete", "Delete it, leave the gap", "מחיקת הקטע, להשאיר רווח");
        put("region_silence", "Silence it", "השתקה");
        put("region_wear", "Print tape wear", "הטבעת שחיקת טייפ");
        put("region_echo", "Print the echo", "הטבעת האקו");
        put("region_copy", "Copy", "העתקה");
        put("region_cut", "Cut it out and close the gap", "גזירה וסגירת הרווח");
        put("region_duplicate", "Duplicate it", "שכפול");
        put("region_paste_over", "Paste here, over what is there", "הדבקה כאן, במקום מה שיש");
        put("region_paste_insert", "Paste here and push the rest along", "הדבקה כאן ודחיפת ההמשך");
        put("region_copied", "Copied %s", "הועתק: %s");
        put("region_nothing_copied", "Nothing has been copied yet.", "עדיין לא הועתק שום דבר.");
        put("region_track_menu", "Track menu\u2026", "תפריט הערוץ\u2026");
        put("region_all_tracks", "Edit all tracks between A and B\u2026", "עריכת כל הערוצים בין A ל-B\u2026");
        put("region_cannot_split", "Too close to the edge of the region to split there.", "קרוב מדי לקצה הקטע כדי לפצל שם.");
        put("region_no_join", "This is the last region on the track.", "זה הקטע האחרון בערוץ.");
        put("fade_len_title", "How long?", "באיזה אורך?");
        put("fade_whole", "The whole region", "כל הקטע");
        put("gain_title", "Change the level by", "שינוי עוצמה ב-");

        // Commands, as the action list and the shortcut hints show them
        put("actions_title", "What can be done", "מה אפשר לעשות");
        put("actions_note", "Everything, with the key that does it.", "הכול, עם המקש שמפעיל אותו.");
        put("cmd_play", "Play or stop", "ניגון או עצירה");
        put("cmd_record", "Record", "הקלטה");
        put("cmd_stop", "Stop", "עצירה");
        put("cmd_start", "Go to the start", "מעבר להתחלה");
        put("cmd_end", "Go to the end", "מעבר לסוף");
        put("cmd_back", "Back one grid step", "צעד רשת אחורה");
        put("cmd_forward", "On one grid step", "צעד רשת קדימה");
        put("cmd_back_bar", "Back one bar", "תיבה אחורה");
        put("cmd_forward_bar", "On one bar", "תיבה קדימה");
        put("cmd_mark_a", "Mark A here", "סימון A כאן");
        put("cmd_mark_b", "Mark B here", "סימון B כאן");
        put("cmd_loop", "Loop between A and B", "לולאה בין A ל-B");
        put("cmd_click", "Metronome", "מטרונום");
        put("cmd_snap", "Snap to the grid", "הצמדה לרשת");
        put("cmd_grid", "Next grid division", "חלוקת רשת הבאה");
        put("cmd_ripple", "Ripple: edits move what follows", "Ripple: עריכה מזיזה את ההמשך");
        put("cmd_undo", "Undo", "ביטול");
        put("cmd_redo", "Redo", "שחזור");
        put("cmd_split", "Split the region at the head", "פיצול הקטע בראש הניגון");
        put("cmd_delete", "Delete the region", "מחיקת הקטע");
        put("cmd_cut", "Cut the region", "גזירת הקטע");
        put("cmd_copy", "Copy the region", "העתקת הקטע");
        put("cmd_paste", "Paste at the head", "הדבקה בראש הניגון");
        put("cmd_duplicate", "Duplicate the region", "שכפול הקטע");
        put("cmd_region_menu", "Region menu", "תפריט הקטע");
        put("cmd_zoom_in", "Zoom in", "התקרבות");
        put("cmd_zoom_out", "Zoom out", "התרחקות");
        put("cmd_zoom_fit", "Show the whole song", "הצגת כל השיר");
        put("cmd_track_1", "Pick track 1", "בחירת ערוץ 1");
        put("cmd_track_2", "Pick track 2", "בחירת ערוץ 2");
        put("cmd_track_3", "Pick track 3", "בחירת ערוץ 3");
        put("cmd_track_4", "Pick track 4", "בחירת ערוץ 4");
        put("cmd_arm_1", "Arm track 1", "הקלטה לערוץ 1");
        put("cmd_arm_2", "Arm track 2", "הקלטה לערוץ 2");
        put("cmd_arm_3", "Arm track 3", "הקלטה לערוץ 3");
        put("cmd_arm_4", "Arm track 4", "הקלטה לערוץ 4");
        put("cmd_mute", "Mute the track", "השתקת הערוץ");
        put("cmd_solo", "Solo the track", "סולו לערוץ");
        put("cmd_track_menu", "Track menu", "תפריט הערוץ");
        put("cmd_actions", "What can be done\u2026", "מה אפשר לעשות\u2026");
        put("cmd_help", "Guide", "מדריך");
        put("cmd_menu", "Main menu", "התפריט הראשי");
        put("pick_a_region", "Tap a region first.", "קודם מקישים על קטע.");
        put("ripple_on", "Ripple on: taking audio out closes the gap, pasting pushes the rest along.",
                "Ripple דלוק: הוצאת אודיו סוגרת את הרווח, והדבקה דוחפת את ההמשך.");
        put("ripple_off", "Ripple off: edits leave the rest where it is.", "Ripple כבוי: עריכה משאירה את השאר במקום.");
        put("desk_hello", "Big screen: the toolbar, the grid and the keyboard are on. Press / for the list of what the keys do.",
                "מסך גדול: סרגל הכלים, הרשת והמקלדת פעילים. מקש / פותח את רשימת הפעולות.");
        put("snap_label", "SNAP", "SNAP");
        put("ripple_label", "RIPPLE", "RIPPLE");
        put("actions_label", "ACTIONS", "פעולות");

        put("edit_hint", "Set A and B, then hold the tape window \u2014 or use the menu.", "הצב A ו-B, ואז לחיצה ארוכה על חלון הטייפ \u2014 או דרך התפריט.");

        // Main menu
        put("menu_title", "Slil", "סליל");
        put("menu_sessions", "Sessions…", "סשנים…");
        put("menu_new", "New session", "סשן חדש");
        put("menu_import", "Import audio…", "ייבוא אודיו…");
        put("menu_export", "Export / share…", "ייצוא / שיתוף…");
        put("menu_merge", "Merge tracks…", "מיזוג ערוצים…");
        put("menu_align", "Align recording (latency)…", "יישור הקלטה (השהיה)…");
        put("menu_settings", "Settings…", "הגדרות…");
        put("menu_help", "Guide", "מדריך");
        put("menu_about", "About", "אודות");

        // Sessions
        put("sessions_title", "Sessions", "סשנים");
        put("session_default", "Session %d", "סשן %d");
        put("session_name", "Session name", "שם הסשן");
        put("session_rename", "Rename", "שינוי שם");
        put("session_duplicate", "Duplicate", "שכפול");
        put("session_copy", "%s copy", "%s (עותק)");
        put("session_delete_q", "Delete \"%s\" and all its recordings? This cannot be undone.", "למחוק את \"%s\" ואת כל ההקלטות שבו? אי אפשר לבטל את זה.");
        put("session_empty", "empty", "ריק");
        put("session_import_zip", "Open a session file (ZIP)…", "פתיחת קובץ סשן (ZIP)…");
        put("session_current", "open now", "פתוח כעת");

        // Track menu
        put("track_title", "Track %d", "ערוץ %d");
        put("track_rename", "Name…", "שם…");
        put("track_name", "Track name", "שם הערוץ");
        put("track_input", "Input channel…", "ערוץ כניסה…");
        put("track_input_n", "Input %d", "כניסה %d");
        put("track_import", "Import audio here…", "ייבוא אודיו לכאן…");
        put("track_clear", "Clear track", "ניקוי הערוץ");
        put("track_erase", "Edit between A and B…", "עריכה בין A ל-B…");
        put("track_reverse", "Reverse (play backwards)", "היפוך (ניגון לאחור)");
        put("track_merge", "Merge into this track…", "מיזוג לערוץ הזה…");
        put("track_share", "Share this track (WAV)", "שיתוף הערוץ (WAV)");
        put("track_reset", "Reset strip", "איפוס הכפתורים");
        put("track_empty", "This track is empty.", "הערוץ ריק.");
        put("need_marks", "Set marks A and B first.", "קודם מציבים את הסימנים A ו-B.");

        // Merge
        put("merge_title", "Merge tracks", "מיזוג ערוצים");
        put("merge_pick", "Which tracks to mix together?", "אילו ערוצים למזג?");
        put("merge_dest", "Onto which track?", "לאיזה ערוץ?");
        put("merge_echo", "Include the echo", "כולל האקו");
        put("merge_note", "The chosen tracks are mixed with their tone, compressor and fader settings onto one track; the others are emptied. You can undo it.",
                "הערוצים שנבחרו מתמזגים לערוץ אחד עם הגדרות הטון, הקומפרסור והפיידר שלהם, והאחרים מתרוקנים. אפשר לבטל.");
        put("merge_need", "Choose at least one track that has audio.", "יש לבחור לפחות ערוץ אחד שיש בו אודיו.");

        // Import
        put("import_title", "Import audio", "ייבוא אודיו");
        put("import_to", "To which track?", "לאיזה ערוץ?");
        put("import_stereo", "Stereo: tracks %d and %d", "סטריאו: ערוצים %d ו-%d");
        put("import_at", "Where on the tape?", "לאיזה מקום בטייפ?");
        put("import_at_start", "At the start", "בתחילת הטייפ");
        put("import_at_head", "At the current position", "במיקום הנוכחי");
        put("import_reading", "Reading the file…", "קורא את הקובץ…");
        put("import_bad", "This file could not be read as audio.", "לא ניתן לקרוא את הקובץ כאודיו.");
        put("import_replace_note", "Audio already on the track in that stretch is replaced. You can undo it.", "אודיו שכבר קיים בערוץ בקטע הזה יוחלף. אפשר לבטל.");

        // Export
        put("export_title", "Export / share", "ייצוא / שיתוף");
        put("export_mix_wav", "Full mix – WAV (24-bit)", "מיקס מלא – WAV (24 ביט)");
        put("export_mix_wav16", "Full mix – WAV (16-bit)", "מיקס מלא – WAV (16 ביט)");
        put("export_mix_m4a", "Full mix – M4A (small file)", "מיקס מלא – M4A (קובץ קטן)");
        put("export_stems", "Each track as its own WAV", "כל ערוץ כקובץ WAV נפרד");
        put("export_session", "Whole session (ZIP)", "הסשן כולו (ZIP)");
        put("export_rendering", "Rendering…", "מעבד…");
        put("export_what", "What to do with it?", "מה לעשות עם הקובץ?");

        // Alignment
        put("align_title", "Align recording", "יישור הקלטה");
        put("align_text",
                "Every phone delays sound a little on the way out and on the way in. Slil compensates automatically, and this test fine-tunes it for the way you are connected now (%s).\n\nPut the phone on a table in a quiet room, WITHOUT headphones, with the volume up. You will hear a few short bursts of noise.\n\nCurrent correction: %s ms",
                "כל טלפון משהה מעט את הצליל ביציאה ובכניסה. סליל מפצה על כך אוטומטית, והבדיקה הזו מכווננת את הפיצוי לחיבור הנוכחי (%s).\n\nהנח את הטלפון על שולחן בחדר שקט, בלי אוזניות, עם ווליום גבוה. יישמעו כמה פרצי רעש קצרים.\n\nתיקון נוכחי: %s אלפיות שנייה");
        put("align_start", "Run the test", "הרצת הבדיקה");
        put("align_ok", "Aligned: correction is now %s ms.", "בוצע יישור: התיקון כעת %s אלפיות שנייה.");
        put("align_fail", "Could not hear the test sound clearly. Raise the volume, unplug headphones and try again in a quiet room.", "לא הצלחתי לשמוע את צליל הבדיקה בבירור. הגבר ווליום, נתק אוזניות ונסה שוב בחדר שקט.");
        put("align_need_mic", "The test needs the microphone.", "הבדיקה צריכה את המיקרופון.");
        put("align_manual", "By hand (ms)", "כיוון ידני (ms)");
        put("route_speaker", "phone speaker", "רמקול הטלפון");
        put("route_wired", "wired headphones", "אוזניות חוט");
        put("route_usb", "USB audio", "ממשק USB");
        put("route_bt", "Bluetooth", "בלוטות'");

        // Input menu
        put("input_title", "Input", "כניסה");
        put("input_auto", "Automatic", "אוטומטי");
        put("input_builtin", "Phone microphone", "מיקרופון הטלפון");
        put("input_wired", "Headset microphone", "מיקרופון אוזניות");
        put("input_usb", "USB audio", "ממשק USB");
        put("input_bt", "Bluetooth microphone", "מיקרופון בלוטות'");
        put("input_other", "Other input", "כניסה אחרת");
        put("input_raw", "Best quality: no phone voice processing", "איכות מיטבית: בלי עיבוד הקול של הטלפון");
        put("input_raw_note", "The phone's automatic gain, noise gating and echo cancelling are made for speech and spoil music. Leave this on, and set the level with GAIN while watching the meter.",
                "הגברה אוטומטית, שער רעשים וביטול הד של הטלפון מיועדים לדיבור ומקלקלים מוזיקה. כדאי להשאיר את זה דלוק ולכוון עוצמה עם GAIN תוך מעקב אחרי המד.");

        // Settings
        put("settings_title", "Settings", "הגדרות");
        put("set_language", "Language", "שפה");
        put("set_lang_auto", "Same as the phone", "כמו הטלפון");
        put("set_theme", "Appearance", "מראה");
        put("set_theme_auto", "Same as the phone", "כמו הטלפון");
        put("set_theme_light", "Light", "בהיר");
        put("set_theme_dark", "Dark", "כהה");
        put("set_awake", "Keep the screen on while the app is open", "להשאיר את המסך דלוק כשהאפליקציה פתוחה");
        put("set_haptics", "Vibrate lightly on buttons", "רטט קל בלחיצה על כפתורים");
        put("set_desk", "Big-screen features", "תכונות מסך גדול");
        put("set_desk_auto", "When plugged into a screen", "כשמחובר למסך");
        put("set_desk_on", "Always on", "תמיד דלוק");
        put("set_desk_off", "Always off", "תמיד כבוי");

        // Tempo
        put("tempo_title", "Tempo (BPM)", "טמפו (BPM)");

        // Notification
        put("notif_channel", "Recording and playback", "הקלטה וניגון");
        put("notif_recording", "Recording", "מקליט");
        put("notif_playing", "Playing", "מנגן");
        put("notif_stop", "Stop", "עצירה");

        // About
        put("about_text", "Slil %s\nA 4-track tape recorder.\n\nEverything stays on your phone: no account, no ads, no data collected.",
                "סליל %s\nמקליט 4 ערוצים בסגנון טייפ.\n\nהכול נשאר בטלפון שלך: בלי חשבון, בלי פרסומות ובלי איסוף מידע.");
    }
}
