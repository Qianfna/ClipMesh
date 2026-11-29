import json
import tempfile
from pathlib import Path
from unittest.mock import patch
from django.contrib.auth import get_user_model
from django.core.management import call_command
from django.test import Client, TestCase
from .models import AdministratorState, AdministratorSetup, AuditEvent

class AdministratorUsernameTests(TestCase):
    def setUp(self):
        self.user = get_user_model().objects.create_superuser("admin", password="Correct-original-password-12")
        self.state = AdministratorState.objects.create(user=self.user, must_change_password=False, is_primary=True)
        self.client.force_login(self.user)

    def test_rename_preserves_identity_password_permissions_and_session(self):
        pk = self.user.pk
        response = self.client.post("/manage/profile/", {"username":"Qianfan", "current_password":"Correct-original-password-12"})
        self.assertEqual(response.status_code,302)
        self.user.refresh_from_db()
        self.assertEqual(self.user.pk,pk)
        self.assertEqual(self.user.username,"Qianfan")
        self.assertTrue(self.user.is_active and self.user.is_staff and self.user.is_superuser)
        self.assertTrue(self.user.check_password("Correct-original-password-12"))
        self.assertEqual(self.client.session["_auth_user_id"], str(pk))
        self.client.logout()
        self.assertFalse(self.client.login(username="admin", password="Correct-original-password-12"))
        self.assertTrue(self.client.login(username="Qianfan", password="Correct-original-password-12"))
        event=AuditEvent.objects.get()
        self.assertEqual((event.actor,event.target),("admin","Qianfan"))
        self.assertNotIn("Correct-original-password-12",str(list(AuditEvent.objects.values())))

    def test_incorrect_password_cannot_rename(self):
        response=self.client.post("/manage/profile/",{"username":"Qianfan","current_password":"incorrect"})
        self.assertContains(response,"当前密码不正确")
        self.user.refresh_from_db();self.assertEqual(self.user.username,"admin")

    def test_duplicate_or_reserved_username_rejected(self):
        get_user_model().objects.create_user("ExistingName",password="another-password-12")
        for name in ["existingname","qa-ui-private","not a valid name"]:
            response=self.client.post("/manage/profile/",{"username":name,"current_password":"Correct-original-password-12"})
            self.assertEqual(response.status_code,200)
            self.user.refresh_from_db();self.assertEqual(self.user.username,"admin")

    def test_only_current_authenticated_admin_and_csrf(self):
        self.client.logout()
        self.assertEqual(self.client.post("/manage/profile/",{"username":"NewName"}).status_code,302)
        normal=get_user_model().objects.create_user("staff-user",is_staff=True)
        self.client.force_login(normal)
        self.assertEqual(self.client.get("/manage/profile/").status_code,302)
        client=Client(enforce_csrf_checks=True);client.force_login(self.user)
        self.assertEqual(client.post("/manage/profile/",{"username":"NewName","current_password":"Correct-original-password-12"}).status_code,403)

    def test_recovery_command_uses_primary_identity_after_rename(self):
        self.user.username="Qianfan";self.user.save(update_fields=["username"])
        with tempfile.TemporaryDirectory() as directory:
            private=Path(directory)/"admin-setup.private"
            with patch("console.management.commands.create_admin_setup.Path",return_value=private):
                call_command("create_admin_setup")
            value=json.loads(private.read_text())
            self.assertEqual(value["username"],"Qianfan")
            self.assertEqual(AdministratorSetup.objects.get().user_id,self.user.pk)

