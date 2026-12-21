"""Protection labels derived from fresh service checks and confirmed settings."""
STALE_SECONDS = 10


def healthy(state, sample_age=0):
    return (state.get("healthy", state.get("connected", False))
            and state.get("enabled", False) and state.get("connected", False)
            and sample_age + max(0, state.get("heartbeatAge", 0)) / 1000 <= STALE_SECONDS
            and not state.get("unreachable", False))


def protected(state, sample_age=0, now_epoch=None):
    now = state.get("nowEpoch", 0) if now_epoch is None else now_epoch
    return (healthy(state, sample_age) and not state.get("faulted", False)
            and not state.get("advanced", False)
            and (state.get("on", False) or state.get("restrictEnd", 0) > now))


def status_detail(state, sample_age=0, now_epoch=None):
    if state.get("unreachable"):
        return "Service unavailable. Retrying automatically. Check Accessibility settings if this continues."
    if state.get("faulted"):
        return "Stored settings are damaged. Protection cannot be verified. See recovery instructions in Settings."
    if state.get("advanced"):
        return "Advanced Protection prevents blocking."
    if not state.get("enabled"):
        return "Accessibility service is off. Enable NoDoomScroll in Accessibility settings."
    if not state.get("connected"):
        return ("Accessibility is enabled, but the service is disconnected or malfunctioning. "
                "Turn it off and on in Accessibility settings, or tap Refresh connection.")
    if (sample_age + max(0, state.get("heartbeatAge", 0)) / 1000 > STALE_SECONDS
            or state.get("serviceState") == "stalled"):
        return "Protection checks have stopped responding. Try turning the accessibility service off and on."
    if state.get("serviceState") == "error":
        return "The last protection check failed. Retrying automatically. Copy diagnostics if this continues."
    if not healthy(state, sample_age):
        return "The service is starting. Waiting for its first successful protection check."
    if not state.get("on") and not protected(state, sample_age, now_epoch):
        return "The service is responding. Protection is turned off."
    return "The service is responding and protection checks are current."
