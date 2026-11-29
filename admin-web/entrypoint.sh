#!/bin/sh
set -eu
python manage.py migrate --noinput
python manage.py bootstrap_admin
exec gunicorn config.wsgi:application --bind 0.0.0.0:8791 --workers 1 --threads 4 --timeout 45 --worker-tmp-dir /tmp --no-control-socket --access-logfile /dev/null --error-logfile -
