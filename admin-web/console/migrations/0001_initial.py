from django.conf import settings
from django.db import migrations, models
import django.db.models.deletion

class Migration(migrations.Migration):
    initial = True
    dependencies = [migrations.swappable_dependency(settings.AUTH_USER_MODEL)]
    operations = [migrations.CreateModel(name="AuditEvent", fields=[("id", models.BigAutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")), ("created_at", models.DateTimeField(auto_now_add=True, verbose_name="时间")), ("actor", models.CharField(max_length=150, verbose_name="管理员")), ("action", models.CharField(max_length=120, verbose_name="操作")), ("target", models.CharField(blank=True, max_length=200, verbose_name="对象"))], options={"ordering": ["-created_at"], "verbose_name": "操作记录", "verbose_name_plural": "操作记录"}), migrations.CreateModel(name="AdministratorState", fields=[("id", models.BigAutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")), ("must_change_password", models.BooleanField(default=True)), ("user", models.OneToOneField(on_delete=django.db.models.deletion.CASCADE, to=settings.AUTH_USER_MODEL))])]
