# خط التحضير والتدريب الآلي على الخادم (`fasih_pipeline`)

ينفّذ هذا المجلد الوحدات **(ب، ج، د)** لتحويل تسجيلات `VoiceStudioActivity` القادمة من أندرويد إلى صوت `Fasih Compact` جاهز ومختبَر دون تدخل يدوي:

1. **الوحدة (ب) — التحضير والتنظيف الآلي (`audio_prep.py`, `synthesizer.py`, `auto_qc.py`):**
   - التحقق من `metadata.csv` و`wavs/*.wav` وتوحيدها إلى `24 kHz / 16-bit PCM / Mono`.
   - قصّ الصمت، موازنة مستوى الصوت (`-23 dBFS`)، وحساب `RHV_F0_MIN` و`RHV_F0_MAX` تلقائياً من المئين الـ 5 والـ 95 لتردد صوت المتحدث.
   - توسيع الكوربس عبر محرك استنساخ صوتي قابل للتبديل (`HttpCloneBackend` أو `CommandCloneBackend` أو `PassthroughDemoBackend` للاختبار).
   - حذف العينات الخام المرفوعة تلقائياً فور التجهيز التزاماً بالخصوصية.
   - مصفاة `Auto-QC`: استبعاد المقاطع القصيرة/المشبّعة/منخفضة `SNR` أو غير المتطابقة مع نصها عبر `ASR` عربي (`FasterWhisperAsrBackend`).
2. **الوحدة (ج) — محرك التدريب القياسي (`trainer.py`):**
   - استدعاء [`train_compact_voice.sh`](../native/fasih-engine/train_compact_voice.sh) بالضوابط المجربة (`RHV_VOICED_OK=h,Q`, `RHV_LF0_CLEAN=1`, `RHV_PAU_SILENT=1`) ثم تغليف الحزمة في `{Name}_Android.zip` مع بصمة `SHA-256`.
3. **الوحدة (د) — بوابة القبول الآلية (`smoke_test.py`):**
   - اختبار الصوت الناتج على 10 جمل عربية مرجعية عبر `libRHVoice.so` (`LibRhvoiceSynthBackend`) والتحقق من المدة والشدة وعدم القصّ ووضوح `ASR` قبل اعتماد النتيجة (`PASSED` / `FAILED_QC`).

## تشغيل الاختبارات (بدون الاعتماد على GPU)
```bash
cd server
python3 -m unittest discover -s tests -v
```

## تشغيل خادم الـ API بوضع التجربة (`--dry-run`)
```bash
cd server
python3 -m fasih_pipeline.api_server --host 127.0.0.1 --port 8080 --dry-run
```
