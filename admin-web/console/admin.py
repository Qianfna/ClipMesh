from datetime import datetime
from django.contrib import messages
from django.http import HttpResponseForbidden
from django.template.response import TemplateResponse
from django.urls import path
from django.shortcuts import redirect
from django.db import IntegrityError, transaction
from django.views.decorators.debug import sensitive_post_parameters
from django.utils.decorators import method_decorator
from unfold.admin import ModelAdmin
from unfold.sites import UnfoldAdminSite
from . import relay
from .forms import InviteForm, ResetPasswordForm, AdministratorUsernameForm
from .models import AdministratorState, AuditEvent

class ClipMeshAdminSite(UnfoldAdminSite):
    site_header = "ClipMesh"
    site_title = "ClipMesh 管理后台"
    index_title = "概览"
    enable_nav_sidebar = True

    def has_permission(self, request):
        return request.user.is_active and request.user.is_staff and request.user.is_superuser

    def get_urls(self):
        return [path("profile/", self.admin_view(self.profile), name="clipmesh_profile"), path("invitations/", self.admin_view(self.invitations), name="clipmesh_invites"), path("accounts/", self.admin_view(self.accounts), name="clipmesh_accounts"), path("accounts/<str:username>/", self.admin_view(self.account_detail), name="clipmesh_account")] + super().get_urls()

    @method_decorator(sensitive_post_parameters("current_password"))
    def profile(self, request):
        form = AdministratorUsernameForm(request.user, request.POST if request.method == "POST" else None)
        if request.method == "POST" and form.is_valid():
            previous = request.user.get_username()
            value = form.cleaned_data["username"]
            try:
                with transaction.atomic():
                    request.user.username = value
                    request.user.save(update_fields=["username"])
                    AuditEvent.objects.create(actor=previous, action="修改管理员用户名", target=value)
                request.session.cycle_key()
                messages.success(request, "用户名已修改。下次请使用新用户名登录，密码不变。")
                return redirect("admin:clipmesh_profile")
            except IntegrityError:
                request.user.username = previous
                form.add_error("username", "此用户名已被使用，请换一个名称。")
        return self.render(request, "console/profile.html", "管理员账户", form=form)

    def audit(self, request, action, target=""):
        AuditEvent.objects.create(actor=request.user.get_username(), action=action, target=target)

    def render(self, request, template, title, **context):
        request.current_app = self.name
        return TemplateResponse(request, template, {**self.each_context(request), "is_nav_sidebar_enabled": True, "title": title, **context})

    def overview(self, request):
        try:
            return relay.call("overview")
        except relay.RelayError as error:
            messages.error(request, str(error))
            return {"accounts": [], "invitations": [], "onlineDevices": 0}

    def index(self, request, extra_context=None):
        if not self.has_permission(request):
            return redirect("admin:login")
        data = self.overview(request)
        return self.render(request, "console/dashboard.html", "概览", users=len(data["accounts"]), disabled=sum(a["disabled"] for a in data["accounts"]), invitations=len(data["invitations"]), online=data["onlineDevices"])

    def invitations(self, request):
        codes = []
        form = InviteForm(request.POST if request.method == "POST" and request.POST.get("action") == "create" else None)
        if request.method == "POST":
            try:
                if request.POST.get("action") == "create" and form.is_valid():
                    result = relay.call("invites", {"count": form.cleaned_data["count"]})
                    codes = result["codes"]
                    self.audit(request, "生成邀请码", f"{len(codes)} 个")
                elif request.POST.get("action") == "revoke":
                    identifier = request.POST.get("id", "")
                    if len(identifier) != 64:
                        return HttpResponseForbidden("无效操作")
                    relay.call("invites/revoke", {"id": identifier})
                    self.audit(request, "撤销邀请码", identifier[:12])
                    messages.success(request, "邀请码已撤销。")
                    return redirect("admin:clipmesh_invites")
            except relay.RelayError as error:
                messages.error(request, str(error))
        data = self.overview(request)
        for item in data["invitations"]:
            item["expires"] = datetime.fromtimestamp(item["expiresAt"]).astimezone()
            item["short_id"] = item["id"][:12]
        return self.render(request, "console/invites.html", "邀请码", form=form, invitations=data["invitations"], codes=codes)

    def accounts(self, request):
        data = self.overview(request)
        query = request.GET.get("q", "").strip()[:64]
        users = [u for u in data["accounts"] if query.lower() in u["username"].lower()]
        return self.render(request, "console/accounts.html", "用户账户", accounts=users, query=query)

    @method_decorator(sensitive_post_parameters("password", "confirm"))
    def account_detail(self, request, username):
        data = self.overview(request)
        user = next((u for u in data["accounts"] if u["username"] == username), None)
        if user is None:
            return self.render(request, "console/not_found.html", "账户不存在", status=404)
        form = ResetPasswordForm(request.POST if request.method == "POST" and request.POST.get("action") == "reset-password" else None)
        if request.method == "POST":
            action = request.POST.get("action", "")
            payload = {"username": username, "action": action}
            allowed = {"disable": "停用账户", "enable": "启用账户", "logout-all": "退出全部设备", "revoke-device": "退出指定设备", "reset-password": "重设密码"}
            if action not in allowed:
                return HttpResponseForbidden("无效操作")
            if action == "reset-password":
                if not form.is_valid():
                    return self.render(request, "console/account.html", username, account=user, form=form)
                payload["password"] = form.cleaned_data["password"]
            if action == "revoke-device":
                payload["deviceID"] = request.POST.get("device_id", "")
            try:
                relay.call("accounts", payload)
                self.audit(request, allowed[action], username)
                messages.success(request, "操作已完成。")
                return redirect("admin:clipmesh_account", username=username)
            except relay.RelayError as error:
                messages.error(request, str(error))
        return self.render(request, "console/account.html", username, account=user, form=form)

    @method_decorator(sensitive_post_parameters())
    @transaction.atomic
    def password_change(self, request, extra_context=None):
        identity = request.user.get_username()
        title = "修改管理员密码 · " + identity
        if identity.startswith("qa-ui-"):
            title = "验收测试账号 · " + identity + "（请勿作为正式账号使用）"
        response = super().password_change(request, {**(extra_context or {}), "title": title})
        if request.method == "POST" and response.status_code == 302:
            AdministratorState.objects.filter(user=request.user).update(must_change_password=False)
            self.audit(request, "修改管理员密码")
        return response

site = ClipMeshAdminSite(name="admin")

class AuditAdmin(ModelAdmin):
    change_list_template = "console/audit_list.html"
    list_display = ("created_at", "actor", "action", "target")
    search_fields = ("actor", "action", "target")
    readonly_fields = ("created_at", "actor", "action", "target")
    def has_add_permission(self, request): return False
    def has_change_permission(self, request, obj=None): return False
    def has_delete_permission(self, request, obj=None): return False

site.register(AuditEvent, AuditAdmin)
