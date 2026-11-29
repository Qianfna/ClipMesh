from .models import AdministratorState

def primary_administrator():
    state = AdministratorState.objects.select_related("user").filter(is_primary=True, user__is_active=True, user__is_staff=True, user__is_superuser=True).first()
    return state.user if state is not None else None
