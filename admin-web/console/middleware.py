import hashlib
from django.core.cache import cache
from django.http import HttpResponse
from django.shortcuts import redirect
from .models import AdministratorState

class AdminGuardMiddleware:
    def __init__(self, get_response):
        self.get_response = get_response

    def __call__(self, request):
        if request.path == "/manage/login/" and request.method == "POST":
            # No passwords or raw usernames in cache keys or logs. One Gunicorn
            # worker with threads shares this bounded cache across requests.
            identity = request.POST.get("username", "")[:150] + "|" + request.META.get("REMOTE_ADDR", "")
            key = "login:" + hashlib.sha256(identity.encode()).hexdigest()
            if cache.get(key, 0) >= 10:
                return HttpResponse("尝试次数过多，请15分钟后重试。", status=429)
            cache.add(key, 0, timeout=900)
            cache.incr(key)
        if request.user.is_authenticated and request.user.is_superuser:
            state = AdministratorState.objects.filter(user=request.user).first()
            if state and state.must_change_password and request.path not in {"/manage/password_change/", "/manage/password_change/done/", "/manage/logout/", "/administrator/setup/"} and not request.path.startswith("/static/"):
                return redirect("admin:password_change")
        response = self.get_response(request)
        if not request.path.startswith("/static/"):
            response["Cache-Control"] = "no-store"
        return response
