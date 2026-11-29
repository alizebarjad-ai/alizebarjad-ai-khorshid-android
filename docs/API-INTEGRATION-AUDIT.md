# ممیزی یکپارچگی اپ اندروید و پورتال اعضا

تاریخ بازبینی: ۲۹ نوامبر ۲۰۲۶  
نسخه سورس اپ: 1.2.0 / versionCode 8  
مخزن اپ: `alizebarjad-ai/alizebarjad-ai-khorshid-android`  
مخزن پورتال: `alizebarjad-ai/khorshid-portal-v2`

این ممیزی محدوده **قابلیت‌های عضو** را پوشش می‌دهد. کارتابل‌های معاونت‌ها، مدیرعامل، هیئت‌مدیره و مدیر باشگاه بخشی از اپ عضو نیستند و باید در پنل‌های مستقل خود باقی بمانند.

## ۱. احراز هویت و نشست

- `POST /api/auth/login`
- `GET /api/auth/session`
- `POST /api/auth/logout`
- نشست در Android Keystore با AES-GCM رمزگذاری می‌شود.
- رمز عبور در دستگاه ذخیره نمی‌شود.
- کوکی نشست فقط به `portal.khorshid-mafakher.ir` ارسال می‌شود.
- بررسی Origin و مجوزهای سمت سرور حفظ شده است.

## ۲. داشبورد و اطلاعیه‌ها

- `GET /api/workspace/member`
- اطلاعیه‌های داشبورد، فید عمومی پورتال و فید عمومی وب‌سایت در اپ ادغام می‌شوند.
- اعلان‌های شخصی از پیام‌های مکاتبه جدا هستند.
- `POST /api/workspace/member` با `MARK_NOTIFICATION_READ` برای خواندن اعلان استفاده می‌شود.
- اپ اعلان Push لحظه‌ای ندارد؛ داده‌ها با refresh یا ورود مجدد به صفحه دریافت می‌شوند.

## ۳. مکاتبات

مکاتبات به API جدید `/api/workspace/messages` متصل شده‌اند. استفاده از خلاصه قدیمی `/api/workspace/member?summary=conversations` از مسیر دریافت اپ حذف شده است.

### فهرست و جزئیات
- `GET /api/workspace/messages?folder=inbox`
- `GET /api/workspace/messages?folder=archived`
- `GET /api/workspace/messages?id={conversationId}`

اپ جزئیات رشته را هنگام بازکردن مکاتبه دریافت می‌کند و سپس با `MARK_READ` وضعیت خوانده‌شدن را ثبت می‌کند.

### جست‌وجوی مخاطب
- `GET /api/workspace/messages?contacts=1&q={query}`
- عضو می‌تواند واحد سازمانی یا حساب مجاز را جست‌وجو کند.
- مجوز ارسال به حساب‌ها و واحدها همچنان توسط پورتال کنترل می‌شود.

### ایجاد مکاتبه و پاسخ
- `POST /api/workspace/messages` با action `CREATE`، نوع مخاطب، شناسه، موضوع و متن
- `POST /api/workspace/messages` با action `REPLY`، شناسه مکاتبه و متن

### مدیریت مکاتبه
- `MARK_READ`
- `MARK_UNREAD`
- `ARCHIVE`
- `RESTORE`
- `DELETE`
- حذف، فقط مکاتبه را از حساب جاری پنهان می‌کند و برای طرف مقابل حذف نمی‌شود.

## ۴. ارسال محتوا و پیگیری

- `POST /api/workspace/member` با `CREATE_MEMBER_CONTENT`
- `POST /api/member/files` برای پیوست‌ها
- `GET /api/workspace/member` شامل `member.contentSubmissions`
- `POST /api/workspace/member` با `RESUBMIT_MEMBER_CONTENT`
- `POST /api/workspace/member` با `ARCHIVE_MEMBER_CONTENT`
- `POST /api/workspace/member` با `REQUEST_CONTENT_POINTS`

اپ تاریخچه، وضعیت بررسی و علت اصلاح را نمایش می‌دهد. فایل‌های جدید برای ارسال مجدد باید دوباره انتخاب شوند. محدودیت فعلی اپ برای هر فایل ۴ مگابایت است.

## ۵. درخواست ارتقای نوع عضویت

- `POST /api/workspace/member` با `REQUEST_MEMBERSHIP_UPGRADE`
- درخواست به معاونت اعضا ارجاع می‌شود و نوع عضویت را خودکار تغییر نمی‌دهد.
- پورتال درخواست‌های مشابه را در بازه ۳۰ روز کنترل می‌کند.
- action در schema، permission policy، action ownership و dispatch سمت سرور پیاده‌سازی شده است.

## ۶. پروژه‌ها، برنامه‌ها و فعالیت‌ها

### پیشنهاد پروژه
- `GET /api/projects`
- `POST /api/projects` با `SUBMIT_PROPOSAL`
- اپ از گردش کار اصلی پروژه استفاده می‌کند و از action قدیمی ExternalIntake برای پیشنهاد جدید استفاده نمی‌کند.

### برنامه‌ها و فعالیت‌ها
- `GET /api/member/growth`
- `POST /api/workspace/member` با `REGISTER_PROGRAM` و `CANCEL_PROGRAM_REGISTRATION`
- `POST /api/member/growth` با `EXPRESS_PROGRAM_INTEREST` و `WITHDRAW_PROGRAM_INTEREST`
- تاریخچه حضور، فعالیت و امتیازها از API رشد عضو دریافت می‌شود.
- برای برنامه‌هایی که لینک ثبت‌نام خارجی دارند، اپ لینک برگزارکننده را باز می‌کند.

## ۷. باشگاه‌ها و پرونده عضویت

- فهرست باشگاه‌های فعال از داشبورد عضو
- `REQUEST_CLUB_MEMBERSHIP` و `CANCEL_CLUB_MEMBERSHIP`
- عضویت هم‌زمان در چند باشگاه پشتیبانی می‌شود.
- پرونده عضو، درخواست‌های عنوان حرفه‌ای، صورتحساب‌ها، درخواست خروج و سوابق حق عضویت نمایش داده می‌شوند.
- `REQUEST_MEMBERSHIP_EXIT` فقط درخواست بررسی را ثبت می‌کند و حساب را فوراً غیرفعال نمی‌کند.
- پرداخت حق عضویت فقط در صورت فعال بودن درگاه پورتال قابل انجام است؛ اپ پرداخت را شبیه‌سازی نمی‌کند.
- اعتبارسنجی حرفه‌ای و فرایندهای سنگین مدارک/تعرفه در صفحه رسمی پورتال باقی می‌مانند.

## ۸. موارد خارج از اپ Native یا نیازمند سرویس مستقل

| قابلیت | وضعیت |
|---|---|
| ثبت‌نام اولیه و مدارک عضویت | در پورتال |
| پرداخت آنلاین | وابسته به درگاه فعال پورتال |
| اعتبارسنجی حرفه‌ای کامل | صفحه رسمی پورتال |
| ویرایش پروفایل عمومی پیوند | در سامانه پیوند |
| Push notification | هنوز ارائه‌دهنده و ثبت توکن سمت سرور ندارد |
| کارتابل‌های سازمانی | خارج از محدوده اپ عضو |

## ۹. تست و انتشار

Workflow اندروید اکنون روی push شاخه `main` و pull request اجرا می‌شود و باید تست واحد و `assembleDebug` را انجام دهد. نسخه 1.2.0 تا پیش از موفقیت CI و نصب/آزمون روی دستگاه واقعی، نسخه تأییدشده برای انتشار محسوب نمی‌شود.

تغییرات actionهای ارتقای عضویت و درخواست امتیاز محتوا در پورتال نیز باید با تست CI و deployment پورتال تأیید شوند؛ ثبت commit به‌تنهایی به معنای استقرار موفق نیست.
