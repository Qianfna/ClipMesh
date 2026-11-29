import hashlib
from django.contrib.auth import login
from django.db import IntegrityError, transaction
from django.http import JsonResponse
from django.shortcuts import redirect
from django.template.response import TemplateResponse
from django.utils import timezone
from django.views.decorators.cache import never_cache
from django.views.decorators.debug import sensitive_post_parameters
from django.views.decorators.csrf import csrf_protect
from django.views.csrf import csrf_failure as default_csrf_failure
from .models import AdministratorState, AuditEvent
from .forms import AdministratorCredentialsForm
from .recovery import active_setups, matches_password, recovery_open, revoke_setups

def closed_response(request):
    return TemplateResponse(request, "console/setup_closed.html", status=404)

@never_cache
def csrf_failure(request, reason=""):
    if request.path != "/administrator/setup/":
        return default_csrf_failure(request, reason=reason)
    if not recovery_open():
        return closed_response(request)
    return TemplateResponse(request, "console/setup_csrf_failure.html", status=403)

@never_cache
@csrf_protect
@sensitive_post_parameters("new_password1", "new_password2", "token")
def administrator_setup(request):
    if request.method not in {"GET", "HEAD", "POST"} or not recovery_open():
        return closed_response(request)
    error = ""
    if request.method == "POST":
        token = request.POST.get("token", "")
        if len(token) != 43:
            error = "设置入口无效，请重新双击本机的“设置管理员密码”。"
        else:
            setup = active_setups().filter(token_hash=hashlib.sha256(token.encode()).hexdigest()).first()
            if setup is None or not matches_password(setup):
                return closed_response(request)
            if request.POST.get("action") == "inspect":
                return JsonResponse({"username": setup.user.get_username()})
            if request.POST.get("action") == "cancel":
                with transaction.atomic():
                    revoke_setups(setup.user_id)
                    AuditEvent.objects.create(actor=setup.user.get_username(), action="取消并关闭管理员恢复")
                return closed_response(request)
            form = AdministratorCredentialsForm(setup.user, request.POST)
            if not form.is_valid():
                return TemplateResponse(request, "console/setup.html", {"form": form, "error": ""})
            try:
                with transaction.atomic():
                    # SQLite ignores select_for_update: claim using a conditional
                    # write before transactional reads to serialize submissions.
                    claimed = active_setups().filter(pk=setup.pk, password_stamp=setup.password_stamp, user__password=setup.user.password).update(enabled=False, used_at=timezone.now())
                    if claimed != 1:
                        return closed_response(request)
                    setup.user.refresh_from_db()
                    previous = setup.user.get_username()
                    setup.user.username = form.cleaned_data["username"]
                    user = form.save()
                    revoke_setups(user.pk)
                    AdministratorState.objects.update_or_create(user=user, defaults={"must_change_password": False})
                    AuditEvent.objects.create(actor=previous, action="通过本机授权设置管理员账户并关闭恢复", target=user.get_username())
                    login(request, user, backend="django.contrib.auth.backends.ModelBackend")
            except IntegrityError:
                form.add_error("username", "此用户名已被使用，请换一个名称。")
                return TemplateResponse(request, "console/setup.html", {"form": form, "error": ""})
            return redirect("admin:index")
    response = TemplateResponse(request, "console/setup.html", {"form": AdministratorCredentialsForm(None), "error": error})
    response["Referrer-Policy"] = "same-origin"
    return response
