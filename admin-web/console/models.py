from django.conf import settings
from django.db import models

class AuditEvent(models.Model):
    created_at = models.DateTimeField("时间", auto_now_add=True)
    actor = models.CharField("管理员", max_length=150)
    action = models.CharField("操作", max_length=120)
    target = models.CharField("对象", max_length=200, blank=True)

    class Meta:
        ordering = ["-created_at"]
        verbose_name = "操作记录"
        verbose_name_plural = "操作记录"

class AdministratorState(models.Model):
    user = models.OneToOneField(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    must_change_password = models.BooleanField(default=True)
    is_primary = models.BooleanField(default=False)

    class Meta:
        constraints = [models.UniqueConstraint(fields=["is_primary"], condition=models.Q(is_primary=True), name="one_primary_administrator")]

class AdministratorSetup(models.Model):
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    token_hash = models.CharField(max_length=64, unique=True)
    expires_at = models.DateTimeField()
    used_at = models.DateTimeField(null=True, blank=True)
    enabled = models.BooleanField(default=False)
    password_stamp = models.CharField(max_length=64, blank=True, default="")
