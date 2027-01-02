# Changelog — Nuvio Plus

Changes on top of [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile) 1.1.0-beta.2 at
[`81f836d4`](https://github.com/NuvioMedia/NuvioMobile/commit/81f836d4).
Newest first.

## Next build — WebSocket TV control, Tap Sync, and reliability hardening

- ترقية قناة التحكم بالتلفزيون إلى WebSocket ثنائي الاتجاه مع JSON مُهيكل (`NuvioTV/7`) ونبضات اتصال دورية لاستجابة لحظية للأوامر واكتشاف انقطاع الواي فاي سريعاً، مع تراجع تلقائي كامل لـ `NuvioTV/6` للأجهزة الأقدم.
- إضافة ميزة المزامنة بالضغطة المزدوجة («أسمع صوت / أرى نص») مع زر SDH، وإبقاء التنسيقات (المائل والمسطّر والملوّن) داخل طبقة Compose مع إتاحة السحب الأفقي فوق الترجمة، وإصلاح مسح `aid` وتجمّد تأخير الترجمة في MPV.
- تفعيل تراجع Dolby Vision Profile 7 إلى HEVC في ExoPlayer على التلفزيون، وإضافة `AudioFocus` كامل لـ MPV، وتشديد أمان وسيط البث المحلي (حماية SSRF وحد 503 ومنع `Range` على `.m3u8`).
- توسيع نطاق البحث الصوتي في SmartSync إلى `±120s` مع تنويع المراجع متعددة اللغات، ودعم Windows-1256 في المحرر، وتجاهل ملفات `__MACOSX` في أرشيفات المواسم، وتحصين التنزيلات في الخلفية لـ Android 12+ وتبديل السيرفر والبروفايل.
- Upgrade the TV control channel to full-duplex RFC 6455 WebSocket + structured JSON (`NuvioTV/7`) with periodic keepalive pings and automatic fallback to `NuvioTV/6` for older builds.
- Add double-tap subtitle sync ("I hear speech / I see text") with SDH toggle, keep styled cues in the Compose overlay while enabling horizontal seek over subtitles, and fix MPV `aid` preservation and subtitle delay refresh.
- Enable DV7-to-HEVC fallback in TV ExoPlayer, add full `AudioFocus` handling to TV MPV, and harden the LAN HLS proxy against SSRF, thread exhaustion (`503`), and `.m3u8` `Range` requests.
- Expand SmartSync audio probing to `±120s`, support Windows-1256 in the subtitle editor, skip macOS `__MACOSX` archive metadata, and guard Android 12+ background download foreground-service promotion and account/profile switching.

## Build 42 — Practical SmartSync, live audio fallback, and Arabic fonts

- تستمر المزامنة الذكية في الخلفية عند إغلاق نافذة الترجمة مع إشعار فوري عند اكتمالها، وتعتمد على صوت التشغيل الحي تلقائيًا كبديل في بث HLS/DASH أو الخوادم التي لا تدعم Range.
- تحسّنت موثوقية المزامنة بتفعيل مفككات ترميز الجهاز، وتوسيع نطاق قراءة الصوت، وقبول المرجع النصي الموثوق في الوضع التلقائي، مع دعم أسطر ASS المتداخلة.
- يطبّق مشغل ExoPlayer خط الترجمة المختار (مثل NotoSansArabic وCairo والخطوط المخصصة) فعليًا على الفيديو، ويعرض التلفزيون النصوص العربية بخط NotoSansArabic مع بقاء الشعار والساعة بخط JetBrains Sans.
- Keep SmartSync running after closing the subtitle panel with a completion toast, and fall back to live playback audio when range probing is unavailable.
- Apply selected subtitle fonts (NotoSansArabic, Cairo, and custom fonts) directly in ExoPlayer and render Arabic TV overlay labels with NotoSansArabic while keeping Latin branding/clocks in JetBrains Sans.


- اختر ملف الترجمة المرجعي من الجهاز مباشرة. يقبل وضع «مع ترجمة أخرى» مرجعًا واحدًا عند تحقق المطابقة على امتداد العمل، ويدعم قراءة ملفات الترجمة المحفوظة بترميزات عربية قديمة وUTF-16.
- تظهر النسخة المصححة على التلفزيون حتى لو كانت الترجمة الأصلية بترميز عربي قديم، ويحمّل المشغل النسخة الجديدة عند تكرار المزامنة.
- Subtitle sync can use a reference file picked from storage, a single confidently matched reference in explicit reference mode, and the resolved playback URL for peer-to-peer sources.

## Build 40 — Smart sync and TV connection

- تعرض المزامنة مراحل التحليل في المشغل، وتحدّ الانتظار عند تعطل قراءة الملف أو الصوت. يمكن اختيار مرجع نصي دون انتظار تحليل الفيديو.
- جرّب الاتصال المباشر بعنوان التلفزيون من شاشة الاستقبال إذا تعذّر البحث التلقائي. طابق الرمز على الجهازين قبل البث.
- Show analysis stages, bound waiting for media reads and let manual subtitle reference matching proceed independently.
- Try available local TV addresses, release abandoned pairing attempts and allow direct LAN pairing with confirmation on both devices.

## Build 39 — Tablet sync and TV controls

- افتح «مزامنة تلقائية» من شريط الترجمة في التابلت للمزامنة مع الصوت أو ترجمة أخرى أو تحديد مرجع واستعادة الأصل. يدعم المشغل الترجمات الخارجية للأفلام والحلقات المحمّلة وملفات الجهاز. يوضّح ريموت التابلت سبب تعذّر المزامنة.
- ميّزنا ملفات الترجمة المحمّلة المتطابقة في الاسم واللغة عند اختيار ملف للمزامنة.
- تبقى الترجمة في منتصف العرض عند ضبط ارتفاعها على التلفزيون، وتنتقل لوحة الضبط عند رفع النص. وسّعنا شريط الوقت ووحّدنا ألوان نوافذ البث والتنزيلات والترجمة مع نيفيو.

- Open Auto Sync from the tablet player’s subtitle toolbar for automatic, audio or reference sync and restore. Support local files and downloaded subtitles. Explain unavailable sync in the TV remote.
- Match downloaded sync targets by file identity when labels and languages repeat.
- Center the TV caption during position adjustments, move the settings panel out of its way and widen the timeline. Use Nuvio dialog colors for casting, downloads and subtitle tools.

## Build 38 — TV playback and downloads readability

- أوضحنا أسماء الحلقات وأزرار التشغيل، وحسّنّا تباين الخيار المحدد ومعاينة الترجمة العربية على التلفزيون.
- وزّعنا أدوات المشغل على طرفي الشريط مع إظهار اسم الزر المحدد في الوسط. يظهر الحوار الفعلي عند ضبط التوقيت.
- يعرض المستقبل توصية باستخدام ExoPlayer عند كشف Dolby Vision Profile 7، ويتيح اختيار المحرك يدويًا. تعرض التفاصيل مخزون التشغيل وتوقفات التحميل والإطارات الفائتة في ExoPlayer.

- Improve episode title and play-button contrast, TV settings focus, and the Arabic subtitle preview.
- Group controls at both ends of the timeline and label the focused action in the middle. Show live dialogue during timing adjustments.
- Recommend ExoPlayer for recognized Dolby Vision Profile 7 sources while respecting manual selection. Adjust TV buffering and show live ExoPlayer buffer, stall and dropped frame statistics.

## Build 37 — Downloads, saved subtitles and TV recovery

- افتح خيارات الفيلم من البوستر أو شغّله مباشرة بزر التشغيل. اختر الموسم وتابع الحلقة من آخر موضع محفوظ، مع علامات مشاهدة وبطاقات تتكيف مع عرض الشاشة.
- تتجمع الترجمات المحفوظة حسب العمل والموسم والحلقة. اختر «إضافة ترجمة» للوصول للتنزيلات وسجل المشاهدة. يحذف زر «حذف» النسخة المختارة داخل التطبيق.
- يحتفظ ExoPlayer بترجمات الحلقة المحمّلة عند التبديل من ملف الجهاز، ويزيل المسار المؤقت وحده.
- تستخدم قائمتا MPV نفس المسارات المحدثة. تُرقّم الأسماء المكررة ويظهر اسم ملف الترجمة بدل رمز التخزين متى توفر.
- تظهر عناوين الفصول المرقّمة تلقائيًا بلغة التطبيق مع الاحتفاظ بأسماء المشاهد.
- يظهر ريموت التلفزيون المصغّر في مساحة مستقلة. يحافظ التطبيق على اختيار الترجمة الخارجية عند إعادة الاتصال التلقائي المتوافق بنفس الفيديو والتلفزيون.
- يظهر شريط وقت مختصر عند التقديم والترجيع وترتفع الترجمة فوقه مؤقتًا. تحكّم بالحجم والسطوع والموضع والتوقيت بالسحب من التابلت عند تحديث الطرفين.

- Tap a movie poster for options or use quick play. Browse downloads by season and resume from a highlighted episode with watch progress.
- Browse saved subtitle files by title, season and episode. Add subtitles from downloads or history and delete individual managed copies.
- Keep downloaded subtitles available when switching away from a device file in ExoPlayer.
- Both MPV subtitle pickers share the live track list, number duplicate labels and replace opaque cache names with readable labels.
- Localize automatically numbered chapters while keeping named scenes intact.
- Dock the compact TV remote outside the list and restore the external subtitle choice on compatible automatic reconnects to the same TV and video.
- Seek with a compact timeline and temporary caption lift. Adjust size, brightness, position and timing with sliders when both devices are updated.

## Build 36 — Unified Nuvio TV player, Arabic fonts & direct stream casting

- فتح شاشة استقبال Google TV تلقائيًا على أجهزة التلفزيون مع زر التبديل للتطبيق الكامل ومن داخل الإعدادات، وإعادة تسجيل الاكتشاف تلقائيًا عند تغير الشبكة.
- بدء العرض مباشرة بعد الاقتران، ودعم حفظ حتى 5 أجهزة موثوقة مع زر مرئي لنسيانها، وإضافة `WifiLock` للبث أثناء إطفاء الشاشة، ورسالة إعادة الاتصال التلقائي عند الانقطاع المفاجئ.
- توحيد محرك التشغيل على التلفزيون بين `ExoPlayer` و`MPV` مع أولوية ExoPlayer وإمكانية اختيار MPV لترجمات ASS المدمجة عند تأكيد SDR، والتبديل بين المحركات مع حفظ موضع المشاهدة وأوضاع MPV (`تلقائي`، `سينمائي`، `Remux`، `توافق`) وبطاقة معلومات تقنية دقيقة.
- تقديم/ترجيع تلقائي بدون اشتراط `OK`، وإغلاق الأشرطة والمعلومات بضغطة `Back` واحدة، وتكبير القوائم (7 أسطر) وتصغير بطاقة المعلومات، وتوحيد أرقام الحجم (`100%`) والخلفية (`25%–100%`) وإضافة لون النص ومعاينة بسطرين.
- شريط تقديم/ترجيع تفاعلي في ريموت التابلت والتحكم بمسارات الترجمة والمزامنة الذكية والمحرك من الريموت وإشعار النظام، مع زر «عرض على التلفزيون» داخل المشغل و«متابعة على هذا الجهاز» في الريموت. حدّث الجهازين للتحكم الكامل. يمكن للتلفزيون جلب ملفات HTTPS العامة المتوافقة مباشرة، ويمر الباقي عبر التابلت عند دعم المصدر.
- إضافة خطَي `Noto Sans Arabic` و`Cairo` مجانًا (OFL) ضمن الخطوط المدمجة مع حفظ الخطوط المستوردة على التلفزيون بالبصمة (`SHA-256`) دون إعادة إرسالها كل جلسة، وإصلاح استعادة التأخير بعد المزامنة الذكية.

- Automatically open TV receiver mode on Android TV devices with switches to/from the full app, and re-register mDNS discovery on network changes.
- Start TV playback immediately after pairing, trust up to 5 devices with on-screen forget action, hold a `WifiLock` during casting, and automatically attempt seamless reconnect on unexpected drops.
- Unify TV playback under `TvPlaybackEngine` (`ExoPlayer` + `MPV`) with ExoPlayer-first selection and embedded ASS support on confirmed SDR, snapshot-preserving engine switching, adaptive buffering (`Auto`, `Cinema`, `Remux`, `Compat`), and separate source, decoder and display capability information.
- Add auto-commit seeking (with instant `OK`), single-press `Back` dismissal, 7-row 10-foot menus, compact playback details card, normalized percentage/level labels, text color tone presets, and 2-line preview.
- Add scrubbable seek slider, subtitle track selector, SmartSync controls, engine/preset chips, media notification transport actions (`−10s`/`Play-Pause`/`+10s`/`Stop`), in-player cast button, one-tap tablet resume handoff, and direct/relayed stream casting.
- Bundle built-in `Noto Sans Arabic` and `Cairo` fonts (SIL OFL) with SHA-256 fingerprint caching for imported custom fonts on TV, fix SmartSync undo delay restoration, and clean up unused string keys.

## Build 35 — Smart subtitle timing

- مزامنة الترجمة الخارجية من مكتبة الترجمة للبث والتنزيلات، مع اختيار الصوت أو مرجع نصي واستعادة الأصل.
- تحليل حلقات الموسم المحمّلة في الخلفية وخيار المزامنة بعد التنزيل. على التلفزيون افتح CC واطلب التحليل من التابلت بعد تحديث الطرفين.
- يعتمد التحليل على توفر عينات قابلة للقراءة. عند ضعف الأدلة يبقى التوقيت الحالي.

- Sync external subtitles during streaming or offline playback. Use speech or subtitle timing and keep the original.
- Queue downloaded seasons, opt in to post-download sync, or request analysis from the TV via CC after updating both devices.
- Sources must allow sampling. Inconclusive matches leave playback unchanged.

## Build 34 — Google TV controls and subtitle selection

- اختيار ملفات الترجمة والمسارات النصية المدمجة من التلفزيون. علامة ✓ للمسار الحالي، والتظليل الأبيض لموضع الريموت.
- نقل الاختيار المحفوظ وتأخير الملف تلقائيًا عند توفرهما. حدّث التابلت والتلفزيون معًا.
- أيقونات وتحكم مستوحيان من Nuvio TV، شريط للجزء المحمّل وتأكيد قبل إنهاء البث.

- Select local subtitles and supported embedded text tracks on the receiver. A check marks the current track independently of remote focus.
- Carry the saved selection and file delay when available. Update both devices.
- Adapt Nuvio TV controls, show buffered progress and confirm before ending the stream.

## Build 33 — TV player, direct video switching and audio preferences

- واجهة تلفزيون بخط Nuvio، وشريط وقت تفاعلي ومعاينة موضع الانتقال. ارجع من القائمة الفرعية إلى الزر السابق.
- بدّل الفيلم من «تغيير الفيديو» على جهاز الإرسال دون قطع الجلسة. حدّث الطرفين لتفعيل التبديل ونقل تفضيلات الصوت واللون.
- معلومات مستقلة للمصدر ومفكّك الفيديو ودعم الشاشة. أضيف خط Noto Sans Arabic العادي والعريض للترجمة.

- TV playback now uses Nuvio typography, a seek preview and layered Back navigation.
- Change video from the sender without ending the session. Update both devices to switch queues and carry audio preferences and accent color.
- Separate source metadata, decoder path and display capabilities. Add regular and bold Noto Sans Arabic captions.

## Build 32 — Google TV interface and tablet remote

- شاشة استقبال تعرض اسم التلفزيون وخطوات الاتصال، ورمز اقتران كبير يوضّح متى يلزم التأكيد على جهاز الإرسال.
- قائمة جانبية على التلفزيون تعرض الاختيار والقيم الحالية. يظهر شريط الوقت أعلى الفيديو عند التقديم والترجيع.
- انتظار OK بعد الاقتران لبدء العرض. يتذكّر الطرفان آخر جهاز لمدة ٣٠ يومًا من آخر اتصال عند توفر مخزن المفاتيح. تظهر صيغة المصدر ودعم الشاشة لـ Dolby Vision ضمن معلومات التشغيل.
- زر بث مباشر على بوسترات التنزيلات الجاهزة وبجانب الحلقات والأفلام. لوحة تحكم تعرض التقدّم وتفصل إعدادات الترجمة عن التشغيل.

- TV setup now shows the device name, pairing steps, a large code and confirmation state.
- Navigate a highlighted TV side menu with current values. A top playback bar shows seek progress.
- Press OK to start after pairing. Remember the last device for 30 days after use when Android Keystore is available. Playback info distinguishes source format from reported Dolby Vision display support.
- Cast from downloaded posters and rows. The sender remote separates playback and subtitle controls.

## Build 31 — Episode casting and pairing feedback

- اضغط على الحلقة المكتملة لعرض خيارات التشغيل أو العرض على Google TV. زر ▶ يشغّلها مباشرة على جهازك. تتوفر خيارات البث أيضًا من قائمة البوستر في المكتبة.
- يبقى رمز الاقتران ظاهرًا حتى تأكيد الجهازين، مع توضيح الخطوة المتبقية وزر لإعادة البحث عند الفشل. يبدأ طلب حالة المشغّل فور إرسال الحلقة.

- Tap a downloaded episode to choose local playback or Watch on Google TV. Use ▶ for immediate local playback. Library poster menus also offer casting.
- Keep the pairing code visible while waiting for both confirmations, show which device needs attention, and request player status immediately after sending the episode.

## Build 30 — Google TV playback and Arabic captions

- أخفِ نافذة التحكم بعد الاقتران وتصفّح التطبيق أثناء البث. ارجع عبر زر TV أو أنهِ الجلسة من الإشعار.
- اختر الحلقة أو المسار الصوتي المدعوم من التابلت أو الريموت. أرسل خطك للجلسة واضبط الحدود والخلفية والظل.
- إصلاح اختفاء السطر الأطول عند تداخل الترجمات وضبط اتجاه العربية على واجهة التلفزيون الإنجليزية. حدّث الجهازين للحصول على كل الخيارات.

- Hide paired TV controls while browsing. Reopen with the TV button or disconnect from the notification.
- Pick an episode or supported audio track from either device. Send an imported font for this session and adjust outlines, background and shadow.
- Preserve overlapping cues and render Arabic right-to-left on English TVs. Update both devices for all controls.

## Build 29 — Nuvio TV receiver, subtitle export and Gemini season sharing

- افتح Nuvio Plus على Google TV واختر التلفزيون من تنزيلات الجوال أو التابلت. طابق الرمز على الجهازين وشغّل حلقة أو موسمًا من الشبكة المنزلية دون إعادة ترميز. يعتمد توافق HDR والصوت على التلفزيون.
- تحكم بالترجمة من الريموت أو جهاز الإرسال وعدّل الحجم والارتفاع والسطوع والخط والتوقيت. أبقِ نافذة الإرسال مفتوحة، ويمكن إطفاء الشاشة.
- تحويل الترجمة المحسّنة عند التصدير أو البث إلى `.ass` مطبَّق فيه حجمك وخطك وموقعك وسطوع الـ HDR (`10%–100%`) المخصص في نيفيو، مع إبقاء خيار `.srt` النقي، وحفظ تلقائي للنسختين بجانب الفيلم في مجلد التنزيلات وأزرار مشاركة/تصدير في مكتبة الترجمات، وتمرير الترجمة المحسّنة للمشغلات الخارجية.
- إصلاح مشكلة «حدث خطأ ما» عند مشاركة ترجمة الموسم الكامل إلى تطبيق Gemini في أندرويد: استخدام حزمة `.txt` موحّدة (`text/plain`) بدل إرسال `.zip` غير المدعوم في مشاركة التطبيق، مع إضافة `<queries>` لتطبيقَي Gemini وChatGPT واستخدام قائمة المشاركة عند غياب التطبيق المستهدف.
- ذاكرة معجم تلقائية عبر الحلقات في Gemini API مع تكيّف مهلة `429 Retry-After`، وتوسيع حد الاستجابة إلى 2 ميجابايت، وتجاهل أجزاء التفكير (`thought`)، ومعالجة مقاطع الحجب (`SAFETY`/`RECITATION`) دون إسقاط الحلقة أو باقي الموسم.
- تقليص تضخم المسارات في مشاركة الموسم (أفضل ٣ مسارات للحلقة) وتقسيم المواسم الطويلة تلقائياً إلى دفعات صغيرة (٣ حلقات / ~٤٥٠ ك.ب) مع زر متابعة الدفعة التالية ومطابقة مسار المصدر بين الحلقات.
- دعم استيراد حزم المواسم بصيغة `.txt` (`=== FILE: ... ===`) وملفات `.srt` المحتوية على وسوم التنسيق البسيطة (`<i>`/`<b>`/`<u>`)، وإضافة زر استيراد مباشر داخل نافذة التحرير مع مطابقة التوقيت (`clockId`).
- Pair the built-in Google TV receiver with your phone or tablet and play downloaded episodes directly over a trusted LAN. Video and audio compatibility depends on TV decoders.
- Adjust subtitle size, position, brightness, typeface and delay from either device. Leave the sender dialog open. The screen can turn off.
- Export and stream Nuvio-styled `.ass` subtitles preserving font, size, vertical position, outline, shadow, and HDR brightness (`10%–100%`), alongside plain `.srt` export/share, automatic SAF folder sidecars, and forwarding improved subtitles to external players.
- Fix Android Gemini whole-season share "Something went wrong" error by sending a unified `.txt` season package (`text/plain`) instead of `.zip`, adding `<queries>` visibility for Gemini/ChatGPT, and disambiguating duplicate filenames.
- Add automatic cross-episode glossary memory and `429 Retry-After` rate-limit backoff to Gemini API season translation, raise response cap to 2 MB, filter `thought` parts, and gracefully preserve tiny `SAFETY`/`RECITATION`-blocked slices.
- Compact whole-season chat shares (up to 3 tracks/episode), automatically split large seasons into 3-episode (~450 KB) batches with a Next Batch stepper, and match release hints across season episodes.
- Support `.txt` multi-episode result bundles, benign SRT formatting tags (`<i>`/`<b>`/`<u>`), `clockId` fallback on renamed returns, and an in-dialog document picker for importing results.

## Build 27 — Library downloads UX, remux playback fallback, and faster 80/20 releases

- إعادة تصميم تبويب المكتبة والتنزيلات: إظهار التحميلات النشطة مع سرعة النقل الفورية، وفصل الأفلام عن المسلسلات، وإضافة زر خيارات سريعة على البوسترات وصفوف المسلسلات، وتحسين إدارة الحلقات والمواسم ومكتبة الترجمات.
- إضافة بديل تلقائي لتشغيل ملفات الريمكس ذات شاشة سوداء (Dolby Vision Profile 7/8 إلى طبقة HEVC الأساسية مع مراقب 2.5 ثانية) على ExoPlayer مع الحفاظ على الترجمة المخصصة، وتنظيف التنزيلات المحذوفة من ملفات الجهاز خارج التطبيق.
- تسريع وتبسيط دورة الفحص والإصدار بسياسة 80/20 مع الحفاظ على فحوصات الأمان الأساسية والتوقيع المحمي.
- Library & Downloads redesign: live active downloads with transfer speed, clean Movies vs. Series separation, quick-action menus on posters and series rows, and upgraded Episode Manager and Subtitle Library dialogs.
- ExoPlayer Dolby Vision Profile 7/8 HEVC base-layer fallback (with 2.5s black-screen watchdog) preserving custom subtitles, plus automatic cleanup when downloaded files are deleted externally.
- Streamlined 80/20 PR and single-approval release pipeline while preserving core signing, OSV, lint/Detekt, unit test, and Android 14 upgrade checks.

## Build 26 — Arabic subtitle editing for downloaded seasons

- حسّن ترجمة حلقة أو حلقات الموسم المحمّلة من مكتبة الترجمات. سمّ الملفات باسم العمل والحلقة واحتفظ بتوقيت المسار المرجعي.
- فعّل البحث الاختياري عن اللغة الأصلية والمراجع الناقصة. راجع الأسماء والسياق والنكات والمصطلحات بتعليمات تحرير أشمل.
- شارك النتيجة من تطبيق متوافق مع نيفيو بصيغة SRT أو ZIP ثم أكّد المطابقة. يدعم Gemini API الحفظ المباشر وقد تُحسب رسوم.
- Improve one download or a downloaded season with named files, fixed reference timing and expanded Arabic editing instructions.
- Optionally look up the original language and missing subtitle references. Share SRT or ZIP back from compatible apps and confirm, or save directly via Gemini API. Charges may apply.

## Build 25 — download recovery and subtitle library

- افتح مكتبة الترجمات من التنزيلات أو المشغل لإضافة نسخة من الجهاز وإدارة ترجمات الحلقات والمواسم.
- اختر «إدارة الموسم» أو «تحديد» لحذف حلقات متعددة بعد مراجعة عددها وحجمها، أو لإيقافها واستئنافها.
- تحسّن استئناف الملفات المكتوبة بالكامل، وتظهر مرحلة التحقق قبل إعلان اكتمال التنزيل.
- Manage device, season and offline subtitle copies from Downloads or the Android player.
- Select episodes across seasons or manage one season. Review count and size before deleting.
- Resume synced downloads after interrupted finalization and see a verification state before completion.

## Build 24 — Arabic subtitle editing and faster seeking

- حسّن الترجمة من قائمة ترجمات الفيديو المحمّل على أندرويد. شارك الحوار والتعليمات مع تطبيق محادثة متوافق أو استخدم مفتاح Gemini API لتشغيل النتيجة تلقائيًا. قد تُطبّق رسوم.
- استجابة أسرع للسحب الأفقي مع الحفاظ على مدى السحبة الكاملة.
- On Android, share downloaded dialogue and editing instructions with a compatible chat app. Optional direct Arabic editing uses your Gemini API key and may incur charges. The player retains the reference timestamps.
- Short and medium swipes seek further. Full-width reach stays the same.

## Build 23 — swipe seeking, subtitle selection and CI reliability

- Short horizontal swipes seek more responsively while retaining the range of long swipes.
- Imported files and provider tracks stay distinct in the subtitle list. Browsing another language keeps the player's current choice until you select a track or turn subtitles off.
- PortKit transfer tests can produce fresh evidence independently. The required gate still verifies both the transfer tests and the recorded compatibility evidence. Playback setup retries one corrupt Android image download before measurement.

## Build 22 — personal subtitle library

- Import a ZIP, folder or multiple subtitle files for a season and review matches before saving.
- Automatically restore the matching subtitle offline. Explicit choices and Off take precedence, and deleting a season's subtitle library leaves source files and videos intact.

## Build 21 — Nuvio 1.1.0-beta.2, picture controls, gestures and library

- MPV has manual brightness, contrast and gamma controls for SDR video, with apply and reset. They are disabled for HDR, Dolby Vision or unknown video, and the original picture returns when the source changes.
- ExoPlayer draws ASS subtitles on a separate layer for HDR, HLG, Dolby Vision and unclassified video, so subtitle effects never touch their colors.
- The resize button first returns a pinch-zoomed video to the original picture. Video pinch has a larger dead zone, is damped, and snaps back to 1x near the original size.
- A pinch near a subtitle resizes the subtitle instead of zooming the video, with a wider hit area. Dragging a subtitle follows the finger, subtitles can sit lower, and the Android size limit rises from 40 to 60.
- Title and poster language settings move to their own page: Layout › Title and poster language.
- Cards show the chosen title and poster without first flashing the add-on's version, and no longer refresh at start-up or on every settings sync.
- The Library holds the whole download manager: summary, season queue and every title as a poster. Long-press a poster to play, open details or delete (with the space it frees). All / Movies / Series tabs are remembered per profile.
- Nuvio 1.1.0-beta.2: subtitle outline width and positioned, coloured cues; library genre, year and watched filters; Plex and Silo servers; Stremio tracking add-ons with consent; next-episode source fallback; episode ratings in the add-on's order; mpv-android-lib 0.2.1; Chinese and Ukrainian.
- Shared TMDB requests for cards and the home hero, a bounded per-profile card cache, no repeated download state writes, and exact ABI matching in the updater (x86 no longer matches x86_64).

## Build 20 — player gestures and subtitle control

- Drag a visible text subtitle to move it or pinch to change its size. Separate switches control subtitle movement and size, video zoom, brightness, volume and seeking.
- Subtitle settings include a live preview and separate portrait and landscape positions. The timing panel adjusts delay in 0.1-second steps while the video plays.
- MPV offers an upper secondary subtitle track. The player can remember its own brightness between videos.
- Imported subtitle records include profile, work and video identity. Offline subtitle requests have bounded response sizes and timeouts. Interrupted transfers keep previously saved tracks.
- Identical content-language lookups share a request. Changing account or settings invalidates pending results.

## Build 19 — offline subtitles and device imports

- New downloads save up to five subtitles per language and ten total, using the preferred and secondary languages or the all-languages setting. Existing downloads keep their policy. Explicit hash and filename hints influence candidate order.
- Device subtitle imports are stored privately by profile, work and video. Compatible players can restore the selected file after relaunch.
- APK downloads reject cleartext URLs and insecure redirects. Supabase fallback retries are restricted to configured HTTPS backends.
- Corrected translated format arguments, Bengali locale registration and application attributes inherited from the MPV library.

### Fixed
- **Content languages:** a card whose language lookup failed (offline, timeout) is asked again
  the next time it is shown, instead of keeping the add-on's language until the app restarts;
  changing TMDB settings clears the card results.
- **Content languages setting:** the note under the setting now says correctly where it applies
  (everywhere titles are shown, add-on titles matched by IMDb or TMDB id only).

## Build 18 — content languages for every add-on

### Changed
- **Content languages on the home screen:** the hero at the top of the home screen shows the
  title, description, poster, backdrop and logo in the chosen content languages, from the details
  it already loads (no extra requests). TMDB rows and collections (lists, collections, people,
  discover) give their titles in the language chosen for titles. Fields left on Automatic are
  unchanged.
- **Content languages for every add-on:** titles from add-ons (home rows, catalogs, search,
  library, recommendations) show the chosen title, poster, backdrop and logo. Each card on screen
  asks TMDB once (cached); only titles with an IMDb or TMDB id are matched, others (for example
  anime ids) keep the add-on's data. The add-on's name shows for a moment until TMDB answers.
- **Continue watching and the downloads tab** show titles and artwork in the chosen content
  languages too (episode titles and episode pictures stay as saved).

## Build 17 — Nuvio 1.0.1, smaller install and content languages

### New
- **Content languages, independent of the app language.** Settings → TMDB → Content languages:
  titles, descriptions, episode titles, genres, posters, backdrops and logos, and a fallback
  language, each set on its own to Automatic, English, Arabic or the title's original language.
  One tap sets English titles with Arabic information. They apply to details, seasons and
  episodes and everything that uses them (library, continue watching, downloads, recommendations,
  player). A missing translation uses the fallback language, then the title's own data; nothing is
  machine-translated. Automatic, the default, changes nothing. Needs TMDB enrichment; catalog rows
  and search keep the names the add-on gives.

### Changed
- **Nuvio 1.0.1** is included: TorBox cache matching, a bounded Trakt library refresh, and the
  player timeline no longer adds the gesture-navigation inset on Android.
- **Smaller install:** native libraries are now stripped of debug symbols (one of them was 9.3 MB
  instead of 1.4 MB): the APK is 3 % smaller and the installed app an estimated 10 MB smaller.
- **Memory stays bounded in long sessions:** in-memory caches of details, TMDB data, ratings,
  parental guide and skip times have a size limit and are safe when several screens load at once.

### Checked
- Start, memory, scrolling and touch response against the previous build on the same emulators:
  all within measurement noise. Updates from the previous release and from build 12 keep all data.

## Build 16 — complete engineering checks of Build 15

The complete Build 15 work, published as Build 16 (owner's decision) on 2026-11-26 from commit
`3a0be99`; the app's own updater offers it to Build 15. The notes published with the release said
this build changes nothing in the app itself; that was wrong. These app changes are in it:

### Fixed
- **Deleting a profile** clears that profile's Plus data (subtitle and player settings, download
  queue), and downloads are kept when you switch profiles (#101, finding F1).
- **mpv subtitles:** a styled caption is read again after a seek and on pause/play, so an old
  line no longer stays on screen (#102).
- **Add-ons:** a refresh asked for just after another one ended is no longer dropped (#123,
  B15-ADD-02).
- **In-app update:** the previously downloaded APK is kept until its replacement has downloaded
  completely (#105).
- **Subtitle appearance settings:** the hint lines up with the text around it (#119).

### Security
- Configured add-on, plugin and catalog URLs, and request error text, are no longer written to
  the log (#106, W5-LOG-01).

### Checked
- **Updates from Builds 12, 13 and 14** are each tested on their own, starting from realistic data
  (two profiles, add-ons with a token, subtitle and playback settings, library, theme, downloads,
  a paused episode and the download folder), and every value is checked afterwards.
- **Performance against Build 14** on the same emulators: start, memory, scrolling smoothness and
  touch response, all within measurement noise.
- **Audit of every part of the project**, not only Plus's changes (initial pass of every area, deep
  review of the player engines, HDR and sign-in storage).

## Build 15 — audit and polish

### Changed
- **Season downloads: an episode the first add-on lacks is taken from your other add-ons**, but only
  in the same resolution and release type as the first episode, so the season stays consistent. If no
  add-on has it in that quality, the episode still asks you to choose, as before (owner's choice).
- **A paused episode no longer stops the rest of its season.** Pausing one episode of a season
  download now skips it: the next episodes go on, and the paused one keeps its place and its partial
  file and is never retried by itself. Resuming it while another episode downloads lets it continue
  right after that one, instead of running two downloads at once or stopping the current one.
- **Pause a season, or pause everything.** In Downloads, each season in the queue has its own pause
  button, which stops only that season. "Pause all" pauses every download of the current profile
  (season episodes, films, single episodes) and starts nothing new until "Resume all": a download you
  ask for meanwhile is added paused and starts with "Resume all". "Resume all" continues only what it
  paused, not episodes, seasons or downloads you paused yourself (also one you resumed and paused again
  meanwhile). Partial files are kept. Both are kept across app restarts and are per profile: other
  profiles' downloads go on.
- On Android 14 and later, an episode paused from its notification while the app is hidden lets the
  next one start in the same background download when Android allows it (the episode was running
  after an earlier one); otherwise the queue goes on when you open the app.

### Fixed
- **Smoother two-finger subtitle resize and move.** The size or position no longer jumps when the
  pinch or drag begins, no size hint flashes before the fingers move, and lifting one finger and
  putting it back no longer resizes or moves the subtitles.
- **Screen readers:** each download in the library reads its title and state, the subtitle and audio
  − and + buttons say what they do, and the "Wi-Fi only" switch reads its name (the whole row toggles
  it now).
- **Arabic: subtitle and audio values read the right way round.** Delay, size, brightness and
  amplification showed their sign and unit at the wrong end ("0.250s+", "dB 3-"); they now read
  "+0.250s" and "-3 dB" in every language.
- **Player on Android 16:** the player's status updates now always run on the main thread, which
  ExoPlayer requires. Found by the new Android 16 tests ("Player is accessed on the wrong thread").
- **Downloads to a chosen folder or SD card:** subtitle copies saved next to the video are copied
  in a stream (a large ASS file with fonts no longer loads into memory at once), and a failed copy is
  logged instead of passing silently.
- **Download screens, small polish:** a paused download without a known size no longer shows a moving
  bar; a card without a poster shows a film or series icon; the empty message is centred; in the queue
  the show's title is cut on its own so the season, episode and paused state stay visible; the queue
  buttons move under the title on narrow screens; the Wi-Fi only switch has room from its text; an
  episode can be removed while its source is being searched.
- **Subtitle panel:** "Reset appearance" looks like the other buttons; the AutoSync buttons wrap on
  narrow panels; loading lines shows a spinner and a failed load offers Retry; the − / + buttons have a
  48 dp touch area.
- **Choosing a subtitle while the video buffers no longer pauses it** (ExoPlayer), and a chosen
  add-on subtitle is no longer lost when the player reloads.
- **A resumed download can no longer end up mixed or cut.** If the server sends another version of
  the file, or only part of the rest, the download starts again from the beginning instead of
  appending.
- **Arabic subtitle lines that start with an English word keep their punctuation in place** (mpv).
- **Subtitles:** ASS files with long headers are recognised from any link, drawing commands are not
  shown as text, and `&#39;`-style characters are shown correctly.
- **Downloads in the library show the percentage first.** On a phone the card cut the line after
  "Downloading", so the percentage was hidden; it now reads "40% • Downloading".
- **A download whose partial file was removed now says up front when storage is full.** The space
  check used the saved progress, so after the partial file was cleared it expected only the rest of
  the file, started again from zero and stopped later with a storage error. It now counts what is
  really on storage.
- **Your add-on and debrid tokens are no longer sent to a server that cannot prove who it is.** With
  ExoPlayer, the player accepted any certificate, so on a hostile network (public Wi-Fi) a stream
  request carrying a token could be read. A request that carries a token, cookie or key now goes
  only to a server with a valid certificate for its name, as libmpv already required for every
  stream. Streams without such headers play exactly as before, and servers on your own network
  (a NAS or home media server with a self-signed certificate) keep working.
- **Your tokens no longer follow a redirect to another site.** When a source redirected the
  player to a different site, the player put the stream's Authorization header back on the new
  request, and cookies or key headers went along too. Now they go only to the same site (for
  example api.provider.com → cdn.provider.com) and never from https to http. A token in the link
  itself (?token=, ?api_key=, ?password=) now also needs a valid certificate, as a header token does.
- **Subtitle files picked from the device no longer pile up.** Each pick kept a copy in the app's
  cache. Now each pick removes the copies left from earlier app sessions (nothing refers to them
  after a restart); copies from the current session stay, so a subtitle being shown is never
  removed. Two picks in the same millisecond no longer write to the same file.
- **A subtitle file with another extension is read in its real format.** A file picked from the
  device as `.txt` (or with no extension) was always treated as SRT, so an ASS or VTT file showed
  nothing. Its format is now read from the text, and a file that is no subtitle is refused with a
  message.
- **Moving or resizing subtitles with your fingers no longer stores the settings on every frame.**
  The subtitles follow the fingers as before; their place and size are stored once, when the gesture
  ends (or if the player closes mid-gesture). Before, a one-second drag stored twelve subtitle
  settings about sixty times.
- **Manual subtitle sync works offline for a subtitle picked from the device.** The sync panel
  skipped loading the subtitle lines whenever the phone was offline, even for a file already on the
  phone.
- **A malformed subtitle could freeze a download or the subtitle list.** Subtitles from add-ons are
  read when a download is prepared and in the player. A file with an unclosed tag, brace or paragraph
  repeated made the reader rescan the rest of the file from every position: 60 KB took 5 seconds,
  1 MB minutes, holding up the download. It now reads such files in a fraction of a second; normal
  files give exactly the same lines (60,000 random files compared). Text after a broken tag such as
  `<b ` is no longer dropped.
- **Lists could crash when two sections shared a key that looked like a generated one.** The helper
  that makes repeated list keys unique (home, search, catalogs, collections) could give two entries the
  same key, for example `section`, `section#0`, `section`. It now never reuses a real or generated key;
  lists without such keys keep exactly the keys they had.

## Build 14 — stability: updates, downloads, project safety

### Fixed
- **In-app updates on Android 9.** The app's update check could not read the signature of a
  downloaded update on Android 9 and refused every update as unsigned (builds 12 and 13). Fixed in
  this build. **On Android 9, install this build once from this page** (download the APK and open it;
  your data stays); later updates then work from inside the app. Android 10 and newer were not affected.

### Changed
- **Every release is tested as an update before it is published**: on Android 9 and 14 emulators, from
  the previous release and from build 12, with app data kept. The app's own update check runs on the
  emulator's real Android and must accept the release and refuse an APK with another key, one with the
  old public key and a damaged download. Pull requests run the same check against the published
  release.
- **A merge never publishes a release.** Merged pull requests are built and checked only; a release
  is started by hand for the exact commit and still needs every check and both of the owner's
  approvals, so merging the parts of a build one by one cannot release a partial build. Signing and
  publishing each read the branch head again and refuse a commit the branch has moved past.
- **Failed builds are reported in their run, not as releases.** The report and logs are kept as a
  run artifact; the Releases page lists only published builds (older failure pages stay).
- **Release notes say how to update from build 13 and from build 12**, in English and Arabic.
- **Project documentation describes the new signing key.** The README, the rollback rules and the
  feature list no longer present the old public key as the release key; a rescue build is always
  signed with the current key and has a higher version code.

- **Season downloads: a clear message when the profile changes while a season is being prepared**
  ("The profile changed while the download was being prepared. Try again from the profile you
  want."), instead of the generic "nothing to add". Nothing is queued in either profile.
- **Season downloads: an episode stopped by a profile switch goes back to Waiting**, not "needs a
  choice". Back in its profile it is searched again and downloaded once.

### Added
- **Checks for known vulnerabilities in the app's libraries.** Every full check lists the libraries
  in the release APK and asks the OSV database about them; a known high or critical vulnerability
  stops the build until it is fixed or reviewed with a written reason and an end date.

### Security
- **Guava updated from 33.3.1 to 33.7.2** (Android edition), fixing a high-severity issue in which
  reading crafted serialized data could use up memory (GHSA-xxph-c9ww-hj94). Found by the new
  vulnerability check.

- **Add-on links ask before installing.** A stremio:// or nuvio:// link from a web page or another
  app used to add the add-on at once, without asking. Now the app shows where the add-on comes from
  and adds it only if you confirm, because an add-on sees what you watch and supplies the streams.

### Removed
- **The "accept a new signing certificate" switch of the build workflows.** It belonged to the key
  change of build 13; another key change would need its own reviewed plan.

## Build 13 — new signing key, safer updates and season downloads

### Fixed
- **Pausing a season download pauses the season.** Pausing an episode that came from "download
  season" (or pausing all downloads) used to start the next episode at once. The paused episode now
  keeps its place, and the season continues when you resume it. The downloads screen says why the
  next episode waits; removing the paused episode from the queue skips it.
- **Each profile has its own season queue.** Switching profiles while a season was downloading
  could drop the running episode from the queue and download the next one into the other profile's
  downloads. Every profile now keeps and continues only its own queue. Queues saved by earlier builds
  are kept. Switching profiles while "download season" is still loading the episode list queues
  nothing (it used to queue the season into the profile switched to), and a profile switch no longer
  starts the same episode twice, which restarted its download.
- **The season queue is no longer lost by a damaged entry.** It is read entry by entry, and anything
  unreadable is kept aside instead of erasing the queue. The queue is also stored so that earlier
  builds can still read it.

### Changed
- **New signing key; Android 9 or later.** The key that signed builds 8–12 was public, so anyone
  could make an "update" of the app. This build is signed with a new, protected key and carries
  Android's proof that the old key handed over to it. Install it once from the release page over the
  old app: on Android 9 and later your data is kept, and from then on the phone refuses anything
  signed with the old key. The old app's updater cannot install it. Android 7 and 8 cannot install
  this build and stay on build 12.
- **The in-app updater refuses an update it cannot fully check.** A damaged or unsigned download, or
  an update this app cannot compare with its own signature, is refused with a message (also in
  Arabic) instead of being handed to the installer.
- **Safer builds.** The signing key is never available to builds of code that has not been reviewed.
  A release is published only for a reviewed pull request that passed every check, after the owner
  approves the signing and the publishing. The update check now really compares signing certificates.

## Build 12 — safe upstream sync v2, updater channels, strict tests

### Changed
- **Nuvio releases are prepared for review, never merged on their own.** Each release gets a
  `plus-review/nuvio-<tag>` branch, a review record that maps Nuvio's changes to the Nuvio Plus
  feature registry (`.github/plus/features.json`), checks, and a draft pull request. Stable Nuvio
  releases target `custom-subtitles`, betas the separate `plus-beta` branch. Review branches are
  never rewritten; Nuvio CI files are listed for review instead of being dropped silently.
- **Publishing requires** a merged pull request, every unit test passing (with the real Nuvio Plus
  settings), the update check, the emulator tests and every review record approved for a tested
  commit. Nuvio's own test results are shown next to them for diagnosis only.
- **In-app updates** respect the Stable and Beta channels for Nuvio Plus releases (`custom-N` and
  `custom-N-beta`), offer only an APK built for the device's ABI, and check a downloaded update
  (same app, same signing key, higher version) before the installer opens.
- Emulator test: besides installing over the previous build and opening it, checks that the UI is
  drawn, survives landscape rotation and Back, and starts in Arabic; screenshots are kept.

### Fixed
- The emulator test looked for the new APK in the wrong folder and never installed it.
- A Nuvio test with a 1-second video (treated as a placeholder clip by a newer rule) is replaced by
  Nuvio's own fix.

## Build 12 — gated updates and review fixes

### Changed
- **Nuvio updates go through staging.** The newest stable Nuvio release is merged into `plus-staging`,
  built and checked there, and reaches `custom-subtitles` only when every check passes. Conflicts,
  failed checks and code that overlaps Nuvio Plus features stop the update and are reported as a
  `sync-…` pre-release. Betas are never merged automatically.
- **No APK is published unless every check passes:** the build, all unit tests of the app, an update
  check against the published build (package, signing certificate, version code) and an emulator test
  that installs the previous build, updates it in place, checks that app data stays and opens the app.
  Failed checks publish only a `build-failed-…` pre-release with the errors. The unit tests of the
  Nuvio release a build is based on run alongside; a test may fail only if it fails there too.
- The scheduled pipeline also lives on the repository's default branch, where GitHub runs schedules.
- Build numbers continue from the last published build in every workflow.

### Fixed
- **Season queue:** each episode's source search is its own job. Removing an episode stops only its
  search (before, it could stop another episode's search and stall the queue), and an episode removed
  while its link was being resolved is never downloaded, also in the background.
- **Library downloads:** a finished movie plays even while another copy downloads; a movie and a show
  with the same id no longer share a poster; a failed episode stays visible next to a running one;
  posters read their title and state to screen readers; grouping is a single pass.
- The free space check no longer stops a download when the storage reports no size at all (it
  failed the download tests, which run without real storage).
- The last 16 texts still in English are translated (ratings and a subtitle sync message).

### Added
- Regression tests for settings and downloads saved by the official app or older builds (subtitle
  appearance, the repaired outline width, download records, season queue, download preferences), for
  the library tab and for the in-app updater.

## Build 11 — follows Nuvio automatically

### Added
- **Automatic Nuvio updates.** Every day the fork checks Nuvio's stable branch (`main`); new releases
  are merged with the Nuvio Plus changes and built. A merge that conflicts with Nuvio Plus changes, or
  that touches workflow files, is not published: it shows up as a `sync-needed` pre-release (and an
  issue, when issues are enabled) to merge by hand.
- **In-app updates from this fork.** The update check follows Nuvio Plus releases instead of the
  official app, offers the next build and installs it over the current one.

### Changed
- The version name follows Nuvio's version, e.g. `1.0.0-plus.11`.
- Nuvio's issue housekeeping workflows run only in the official repository.

## Build 10 — review fixes

### Fixed
- **Downloads in a picked folder are only marked complete under their real name.** When the storage
  provider does not rename files, the `.part` file is copied to the final name, checked for size and
  then removed. If that also fails, the file stays as `.part` and still plays in the app.
- **Season downloads keep the quality of the first episode.** Resolution and release type (HDR,
  Dolby Vision, HEVC, remux, AV1) now have to match within a binge group too, so a 4K Dolby Vision
  pick no longer continues with 1080p SDR episodes.

### Added
- A note under subtitle brightness, in the player and in settings, saying where it applies: text
  subtitles and, in ExoPlayer, image subtitles; ASS subtitles drawn by libass keep their brightness.
- Arabic translations for the 30 settings and player texts that were still in English in the
  original app (audio delay, downmix, fallback sources, Continue Watching action and others).

## Build 8 — Downloads in the library, updates in place

(Build 7 did not compile; its changes ship in build 8.)

### Added
- **Downloads tab in the library**, next to *Saved* and *Cloud*. Downloaded movies and shows appear as
  posters, one per title. Running downloads show a progress bar and a badge (downloading, paused,
  failed, waiting in the season queue). Tapping a movie plays it, tapping a show opens its episodes,
  long-pressing opens the title's page. A *Manage downloads* card opens location, Wi-Fi only, running
  downloads and the season queue. The download button in the library header is gone.

### Changed
- **Updates install over the previous build.** Every build is signed with the same key and gets a
  higher version number. Builds 1–6 have to be uninstalled once; from build 8 on, install the new APK
  directly.
- A season download keeps going when the stream list is closed right after choosing it.
- Removing an episode from the season queue while its source is being searched stops that search, so
  the episode is not downloaded afterwards.
- CI runs this fork's unit tests and reports the result in the release notes.

## Build 6 — subtitle outline repair

### Fixed
- **Huge black shapes around subtitles.** An earlier third-party build saved subtitle brightness in the
  outline width setting, and settings sync carried it to the Nuvio account. After signing in, the outline
  was drawn dozens of times too thick (spiky black shapes over the preview and the video). Outline widths
  outside 0–8 now fall back to the default and are corrected in storage, so sync sends the fixed value.

## Build 5 — Nuvio account

### Fixed
- **Nuvio account sign-in.** Builds now connect to the official Nuvio account server (`api.nuvio.tv`),
  so signing in, sync and the other account features work.

## Build 4 — Nuvio Plus

### Changed
- The launcher shows **Nuvio Plus**, so it can be told apart from the official app.
- Release files are named `NuvioPlus-build<N>-<abi>.apk`, with notes taken from this changelog.
- README and changelog describe the fork.

## Build 3 — background season downloads

### Fixed
- **Season downloads in the background (Android 14+).** Android does not let an app start a new
  download job while it is hidden, so remaining episodes would have failed once the app was left.
  The job that finishes an episode now looks up the next one and runs it itself. A chained episode
  stops at once when it is paused or removed from the notification or the app.

### Changed
- The season queue starts new downloads only while the app is visible (or on Android 13 and older)
  and resumes when the app comes back.
- Up to three matching sources are tried per episode. Sources a debrid service reports as not cached
  are skipped; cached ones are preferred.

### Added
- Free space check: a download stops before transferring, with a message such as
  "Not enough free space: 4.2 GB more is needed", when the target storage is too small.

## Build 2 — download location and season downloads

### Added
- **Download location.** App storage, or any folder picked through the system picker (SD cards
  included). Transfers write straight into the folder as `Name.part`, resume after pauses and lost
  connections, and are renamed when complete. Episodes go into a folder named after the show; subtitle
  copies (`Name.ar.srt`) are saved beside the video. Playback works in ExoPlayer and mpv; deleting a
  download removes the video and its subtitle copies.
- **Wi-Fi only** option for new downloads.
- **Download season.** From the stream actions of an episode: download the rest of the season or all
  of it. Episodes run one at a time and each source is looked up right before its turn, matching the
  add-on, binge group, resolution and release type of the first pick. Already downloaded or running
  episodes are skipped and failed ones retried. Episodes without a match stay in the *Season queue*
  with retry and remove buttons. The queue is saved and survives restarts.
- CI publishes the error log as a pre-release when a build fails.

## Build 1 — subtitles

### Added
- **Subtitle brightness** (10–100%), stored with the subtitle appearance and synced like it.
  Applied to the Compose subtitle overlay, ExoPlayer's subtitle view (text and bitmap subtitles, through
  a color filter layer) and mpv subtitle colors.
- **Load subtitle from device.** System file picker; the file is converted to UTF-8 with charset
  detection (Windows-1256 and other legacy encodings) and its language read from the file name.
  Attached to ExoPlayer or mpv without going through AutoSync, which reads over HTTP.
- **Touch gestures.** Vertical swipe in the middle strip or two-finger drag moves subtitles; pinch
  resizes them. The value is shown while moving and saved.
- Three gray subtitle colors; vertical position range widened from 0–200 to 0–600.
- Separate package (`com.nuvio.app.plus`), so the build installs next to the official app.

### Replaced
An earlier third-party modification of this app stored subtitle brightness in the outline-width setting,
which broke settings sync with the official app, and dimmed image subtitles with a wrong formula
(`%` instead of `/`). Both are reimplemented properly here.
