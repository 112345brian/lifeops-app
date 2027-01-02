"""The settings page's editable config: which .env keys, how they are labelled and grouped."""

EDITABLE     = ["PARTNER_NAME", "PARTNER_TASK", "PARTNER_SIGNAL", "FRIENDS_TASK", "FRIEND_NAMES",
                "DISCRETIONARY", "OUTING_COSTS", "YNAB_COVER_ORDER", "YNAB_NO_ASSIGN",
                "EVENT_CALS", "SOCIAL_CAL", "BLOCK_CAL"]
# Human-readable label + one-line help per EDITABLE key, grouped for
# display -- the settings page used to just print the raw .env variable
# name, which meant reading source to know what e.g. YNAB_COVER_ORDER even
# was. Value: (group, label, help).
CONFIG_META = {
    "PARTNER_NAME":       ("Partner", "Partner's name", "Shown in briefings and hangout tracking."),
    "PARTNER_TASK":       ("Partner", "Partner-time task title", "FlowSavvy task title that counts as partner time."),
    "PARTNER_SIGNAL":     ("Partner", "Partner-seen signal phrase", "ntfy signal body that marks partner time done."),
    "FRIENDS_TASK":       ("Friends", "Friends task title", "FlowSavvy task title that counts as a friend hangout."),
    "FRIEND_NAMES":       ("Friends", "Friend names", "Comma-separated names that also count as a hangout."),
    "DISCRETIONARY":      ("Money", "Discretionary categories", "YNAB category names counted as fun money."),
    "OUTING_COSTS":       ("Money", "Per-outing cost estimates", "type:dollars pairs, e.g. concert:40,date:50."),
    "YNAB_COVER_ORDER":   ("Money", "Overspend cover order", "Category drain order when something overspends."),
    "YNAB_NO_ASSIGN":     ("Money", "Never auto-assign to", "Categories the categorizer must never touch."),
    "EVENT_CALS":         ("Calendars", "Paid-event calendars", "calendarId:type pairs feeding the spend projection."),
    "SOCIAL_CAL":         ("Calendars", "Partner's calendar ID", "Used to detect partner time from real events."),
    "BLOCK_CAL":          ("Calendars", "Busy-block calendar ID", "Calendar the panel's \"block this day\" writes to."),
}


def config_groups(env_value):
    """EDITABLE keys bucketed by CONFIG_META's group, in first-seen order --
    the settings page renders one form field per key (human label + help,
    not the raw env var name) inside a handful of labeled groups instead of
    a flat table of 14 anonymous rows."""
    groups = {}
    for key in EDITABLE:
        group, label, help_text = CONFIG_META.get(key, ("Other", key, ""))
        groups.setdefault(group, []).append(
            {"key": key, "label": label, "help": help_text, "value": env_value(key)})
    # "fields", not "items" -- Jinja's `.` access tries getattr() before
    # dict lookup, and dicts already have a real .items() METHOD, so
    # `group.items` in the template would silently resolve to that bound
    # method instead of this list (confirmed 2026-07-13).
    return [{"name": name, "fields": fields} for name, fields in groups.items()]
