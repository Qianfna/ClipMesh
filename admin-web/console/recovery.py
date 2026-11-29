from django.utils import timezone
from django.utils.crypto import constant_time_compare, salted_hmac
from .models import AdministratorSetup

RECOVERY_MINUTES = 10


def password_stamp(user):
    return salted_hmac("clipmesh.admin-recovery.password", user.password, algorithm="sha256").hexdigest()


def active_setups():
    return AdministratorSetup.objects.filter(
        enabled=True, used_at__isnull=True, expires_at__gt=timezone.now(),
        user__is_active=True, user__is_staff=True, user__is_superuser=True,
    ).select_related("user")


def matches_password(setup):
    return bool(setup.password_stamp) and constant_time_compare(setup.password_stamp, password_stamp(setup.user))


def recovery_open():
    return any(matches_password(setup) for setup in active_setups())


def revoke_setups(user_id):
    return AdministratorSetup.objects.filter(user_id=user_id, used_at__isnull=True).update(enabled=False, used_at=timezone.now())
