# جامع الدر المحمدي — حزمة التخريج التلقائي عبر GitHub Actions (V6.0)

تحتوي هذه الحزمة على النسخة الموحّدة **V6.0** (`www/index.html`) مع كامل ملفات البناء التلقائي لتخريج النسخ الثلاث بضغطة زر عبر **GitHub Actions**:

1. **نسخة شاشة المسجد (Android TV Box APK):** `sy.damascus.daralmuhammadi.tv`
   - تتضمن خادم الشبكة المحلية المدمج `LocalLanServer.java` على المنفذ `8080` + إبقاء الشاشة مضاءة دائماً + دعم مشغّل Android TV (Leanback).
2. **نسخة الجوال للتحكم عن بُعد (Android Mobile Controller APK):** `sy.damascus.daralmuhammadi.controller`
   - تتضمن بوابة الاتصال، القوائم الـ 5 المنفصلة، لوحة الماوس والتمرير مع الزوم، والليزر الهوائي بالجيروسكوب.
3. **نسخة الديسكستوب (Windows Portable EXE):** `DarAlMuhammadi-V6.0.0-Windows-Portable.exe`
   - ملف تنفيذي محمول يعمل مباشرة على ويندوز مع خادم LAN مدمج على المنفذ `8080` لاستقبال أوامر الجوال والليزر.

## خطوات التخريج عبر GitHub Actions
1. فك ضغط هذا الملف وارفعه إلى مستودع GitHub جديد (أو حدّث مستودعك الحالي).
2. افتح تبويب **Actions** في GitHub، ثم شغّل Workflow باسم **Build Masjid Al-Durr Al-Muhammadi (3 Releases)** (أو سيعمل تلقائياً فور الرفع إلى `main`).
3. بعد اكتمال البناء (حوالي 3–5 دقائق)، ستجد في أسفل الصفحة تحت **Artifacts** الملفات الثلاثة جاهزة للتحميل والتجربة الفعلية:
   - `DarAlMuhammadi-V6-Android-TV-Box-APK`
   - `DarAlMuhammadi-V6-Android-Mobile-Controller-APK`
   - `DarAlMuhammadi-V6-Windows-Portable-EXE`
