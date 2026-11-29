from django.http import HttpResponseRedirect
from django.urls import path
from console.admin import site
from console.setup import administrator_setup

urlpatterns = [path("", lambda request: HttpResponseRedirect("/manage/")), path("administrator/setup/", administrator_setup, name="administrator_setup"), path("manage/", site.urls)]
