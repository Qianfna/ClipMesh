import os
os.environ.setdefault("DJANGO_SETTINGS_MODULE", "config.settings")
from django.core.wsgi import get_wsgi_application

django_application = get_wsgi_application()

def application(environ, start_response):
    # This container is bound only to loopback and reached through the platform's
    # HTTPS port. Mark that trusted deployment path secure without forwarding
    # client-selected X-Forwarded-Proto values into Django's CSRF decisions.
    if os.environ.get("ADMIN_TESTING") != "1":
        environ["wsgi.url_scheme"] = "https"
    return django_application(environ, start_response)
