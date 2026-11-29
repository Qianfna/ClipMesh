from django.db import migrations, models
from django.utils import timezone


def revoke_legacy_links(apps, schema_editor):
    Setup = apps.get_model("console", "AdministratorSetup")
    Setup.objects.using(schema_editor.connection.alias).filter(used_at__isnull=True).update(enabled=False, used_at=timezone.now())


class Migration(migrations.Migration):
    dependencies = [("console", "0003_primary_administrator")]
    operations = [
        migrations.AddField(model_name="administratorsetup", name="enabled", field=models.BooleanField(default=False)),
        migrations.AddField(model_name="administratorsetup", name="password_stamp", field=models.CharField(max_length=64, blank=True, default="")),
        migrations.RunPython(revoke_legacy_links, migrations.RunPython.noop),
    ]
