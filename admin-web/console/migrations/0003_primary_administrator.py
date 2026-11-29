from django.conf import settings
from django.db import migrations, models

def mark_primary(apps, schema_editor):
    State = apps.get_model("console", "AdministratorState")
    User = apps.get_model(*settings.AUTH_USER_MODEL.split("."))
    user = User.objects.filter(username="admin", is_active=True, is_staff=True, is_superuser=True).first()
    if user is not None:
        State.objects.update_or_create(user_id=user.pk, defaults={"is_primary": True})

class Migration(migrations.Migration):
    dependencies = [("console", "0002_administratorsetup")]
    operations = [migrations.AddField(model_name="administratorstate", name="is_primary", field=models.BooleanField(default=False)), migrations.AddConstraint(model_name="administratorstate", constraint=models.UniqueConstraint(fields=("is_primary",), condition=models.Q(is_primary=True), name="one_primary_administrator")), migrations.RunPython(mark_primary, migrations.RunPython.noop)]
