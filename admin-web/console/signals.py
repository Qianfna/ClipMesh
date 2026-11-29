from django.conf import settings
from django.db.models.signals import pre_save
from django.dispatch import receiver
from .recovery import revoke_setups


@receiver(pre_save, sender=settings.AUTH_USER_MODEL)
def revoke_recovery_on_password_change(sender, instance, raw=False, using="default", update_fields=None, **kwargs):
    if raw or instance.pk is None or (update_fields is not None and "password" not in update_fields):
        return
    previous = sender.objects.using(using).filter(pk=instance.pk).values_list("password", flat=True).first()
    if previous is not None and previous != instance.password:
        # Password binding in the view also rejects bulk updates bypassing signals.
        revoke_setups(instance.pk)
