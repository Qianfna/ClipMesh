from django import forms
from django.contrib.auth import get_user_model
from django.contrib.auth.forms import SetPasswordForm

def validate_admin_username(value, user):
    model = get_user_model()
    value = model.normalize_username(value.strip())
    model._meta.get_field(model.USERNAME_FIELD).clean(value, user)
    if value.lower().startswith("qa-ui-"):
        raise forms.ValidationError("此用户名前缀保留供验收使用，请换一个名称。")
    matches = model.objects.filter(username__iexact=value)
    if user is not None:
        matches = matches.exclude(pk=user.pk)
    if matches.exists():
        raise forms.ValidationError("此用户名已被使用，请换一个名称。")
    return value

class AdministratorUsernameForm(forms.Form):
    username = forms.CharField(label="新用户名", min_length=3, max_length=150)
    current_password = forms.CharField(label="当前密码", widget=forms.PasswordInput(render_value=False))

    def __init__(self, user, *args, **kwargs):
        self.user = user
        super().__init__(*args, **kwargs)
        self.fields["username"].initial = user.get_username()

    def clean_username(self):
        return validate_admin_username(self.cleaned_data["username"], self.user)

    def clean_current_password(self):
        value = self.cleaned_data["current_password"]
        if not self.user.check_password(value):
            raise forms.ValidationError("当前密码不正确。")
        return value

class AdministratorCredentialsForm(SetPasswordForm):
    username = forms.CharField(label="管理员用户名", min_length=3, max_length=150)
    field_order = ["username", "new_password1", "new_password2"]

    def __init__(self, user, *args, **kwargs):
        super().__init__(user, *args, **kwargs)
        self.fields["username"].initial = user.get_username() if user is not None else ""

    def clean_username(self):
        return validate_admin_username(self.cleaned_data["username"], self.user)

class InviteForm(forms.Form):
    count = forms.IntegerField(label="生成数量", min_value=1, max_value=20, initial=1)

class ResetPasswordForm(forms.Form):
    password = forms.CharField(label="新密码", min_length=12, max_length=256, widget=forms.PasswordInput(render_value=False))
    confirm = forms.CharField(label="再次输入", min_length=12, max_length=256, widget=forms.PasswordInput(render_value=False))

    def clean(self):
        result = super().clean()
        if result.get("password") != result.get("confirm"):
            raise forms.ValidationError("两次输入的密码不一致。")
        return result
