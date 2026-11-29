import os
from pathlib import Path
from django.urls import reverse_lazy

BASE_DIR = Path(__file__).resolve().parent.parent
TESTING = os.environ.get("ADMIN_TESTING") == "1"
DATA_DIR = Path(os.environ.get("ADMIN_DATA", "/data"))
SECRET_KEY = "isolated-test-secret-not-for-deployment" if TESTING else Path(os.environ.get("ADMIN_SECRET_FILE", "/run/admin-secret.key")).read_text().strip()
DEBUG = False
ALLOWED_HOSTS = [os.environ.get("ADMIN_HOST", "localhost"), "localhost", "127.0.0.1", "testserver"]
ADMIN_ORIGIN = os.environ.get("ADMIN_ORIGIN", "https://localhost")
CSRF_TRUSTED_ORIGINS = [ADMIN_ORIGIN]
CSRF_FAILURE_VIEW = "console.setup.csrf_failure"
INSTALLED_APPS = ["unfold", "django.contrib.admin", "django.contrib.auth", "django.contrib.contenttypes", "django.contrib.sessions", "django.contrib.messages", "django.contrib.staticfiles", "console"]
MIDDLEWARE = ["django.middleware.security.SecurityMiddleware", "whitenoise.middleware.WhiteNoiseMiddleware", "django.contrib.sessions.middleware.SessionMiddleware", "django.middleware.common.CommonMiddleware", "django.middleware.csrf.CsrfViewMiddleware", "django.contrib.auth.middleware.AuthenticationMiddleware", "console.middleware.AdminGuardMiddleware", "django.contrib.messages.middleware.MessageMiddleware", "django.middleware.clickjacking.XFrameOptionsMiddleware"]
ROOT_URLCONF = "config.urls"
TEMPLATES = [{"BACKEND": "django.template.backends.django.DjangoTemplates", "DIRS": [BASE_DIR / "templates"], "APP_DIRS": True, "OPTIONS": {"context_processors": ["django.template.context_processors.request", "django.contrib.auth.context_processors.auth", "django.contrib.messages.context_processors.messages"]}}]
DATABASES = {"default": {"ENGINE": "django.db.backends.sqlite3", "NAME": ":memory:" if TESTING else DATA_DIR / "admin.sqlite3", "OPTIONS": {"timeout": 20}}}
DEFAULT_AUTO_FIELD = "django.db.models.BigAutoField"
LANGUAGE_CODE = "zh-hans"
TIME_ZONE = "Asia/Shanghai"
USE_I18N = True
USE_TZ = True
STATIC_URL = "/static/"
STATIC_ROOT = BASE_DIR / "staticfiles"
STORAGES = {"default": {"BACKEND": "django.core.files.storage.FileSystemStorage"}, "staticfiles": {"BACKEND": "whitenoise.storage.CompressedStaticFilesStorage"}}
SESSION_COOKIE_NAME = "clipmesh_admin_session"
SESSION_COOKIE_SECURE = not TESTING
SESSION_COOKIE_HTTPONLY = True
SESSION_COOKIE_SAMESITE = "Strict"
SESSION_COOKIE_AGE = 3600
SESSION_EXPIRE_AT_BROWSER_CLOSE = True
CSRF_COOKIE_SECURE = not TESTING
CSRF_COOKIE_SAMESITE = "Strict"
SECURE_CONTENT_TYPE_NOSNIFF = True
SECURE_REFERRER_POLICY = "same-origin"
X_FRAME_OPTIONS = "DENY"
SECURE_HSTS_SECONDS = 31536000 if not TESTING else 0
# Dedicated loopback-bound ingress; the platform terminates HTTPS. Do not trust
# arbitrary client-forwarded headers to choose the Django request scheme.
ADMIN_HTTPS_ONLY = not TESTING
AUTH_PASSWORD_VALIDATORS = [{"NAME": "django.contrib.auth.password_validation.UserAttributeSimilarityValidator"}, {"NAME": "django.contrib.auth.password_validation.MinimumLengthValidator", "OPTIONS": {"min_length": 12}}, {"NAME": "django.contrib.auth.password_validation.CommonPasswordValidator"}, {"NAME": "django.contrib.auth.password_validation.NumericPasswordValidator"}]
CACHES = {"default": {"BACKEND": "django.core.cache.backends.locmem.LocMemCache", "LOCATION": "admin-throttle", "OPTIONS": {"MAX_ENTRIES": 1024}}}
RELAY_URL = os.environ.get("CLIPMESH_RELAY_URL", "http://relay:8790")
ADMIN_SIGNING_FILE = os.environ.get("ADMIN_SIGNING_FILE", "/run/admin-signing.key")
UNFOLD = {"SITE_TITLE": "ClipMesh 管理后台", "SITE_HEADER": "ClipMesh", "SITE_SUBHEADER": "管理后台", "SITE_URL": None, "SITE_SYMBOL": "sync", "SHOW_HISTORY": True, "THEME": "light", "BORDER_RADIUS": "8px", "SIDEBAR": {"show_search": False, "show_all_applications": False, "navigation": [{"title": "同步管理", "items": [{"title": "概览", "icon": "dashboard", "link": reverse_lazy("admin:index")}, {"title": "邀请码", "icon": "confirmation_number", "link": reverse_lazy("admin:clipmesh_invites")}, {"title": "用户账户", "icon": "group", "link": reverse_lazy("admin:clipmesh_accounts")}, {"title": "操作记录", "icon": "history", "link": reverse_lazy("admin:console_auditevent_changelist")}]}]}}
LOGGING = {"version": 1, "disable_existing_loggers": False, "handlers": {"console": {"class": "logging.StreamHandler"}}, "root": {"handlers": ["console"], "level": "WARNING"}, "loggers": {"django.request": {"handlers": ["console"], "level": "ERROR", "propagate": False}}}
UNFOLD["SIDEBAR"]["navigation"][0]["items"].append({"title": "管理员账户", "icon": "manage_accounts", "link": reverse_lazy("admin:clipmesh_profile")})
