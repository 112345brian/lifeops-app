"""NOAA/NWS weather -- free, no-API-key REST API at api.weather.gov.

Forecast location is the Android widget's last-reported phone GPS fix
(location.get_location(), see location.py) when one is on file and not
stale; otherwise the static WEATHER_LAT/WEATHER_LON (.env). Both unset =
the feature no-ops everywhere it's read (current() returns None), same
"blank = disabled" convention as PANEL_URL/WEB_TOKEN in config.py.
"""
import requests
from . import location

_TIMEOUT = 10


def fetch_json(url, *, user_agent):
    """GET `url` from api.weather.gov and parse the JSON body. The real
    transport a `Weather` is built over, with `user_agent` (WeatherSettings.user_agent)
    bound by the composition root (a test passes its own `get_json`)."""
    headers = {"User-Agent": user_agent, "Accept": "application/geo+json"}
    resp = requests.get(url, headers=headers, timeout=_TIMEOUT)
    resp.raise_for_status()
    return resp.json()


def _load_grid_cache(local_kv):
    return local_kv.get("weather_grid_cache", default={})


def _save_grid_cache(data, local_kv):
    local_kv.set("weather_grid_cache", data)


def _resolve_location(state, settings):
    """(lat, lon) strings from the phone's last-reported fix if one is on
    file and fresh, else the static WEATHER_LAT/WEATHER_LON in `settings`, else None."""
    return location.get_location(state=state) or (
        (settings.lat, settings.lon) if settings.lat and settings.lon else None
    )


def _forecast_urls(lat, lon, local_kv, get_json):
    """The /points/{lat},{lon} -> forecast URL mapping is static for a fixed
    location, so it's cached to disk after the first lookup instead of
    hitting NWS's /points endpoint on every briefing run. Keyed by lat/lon,
    so a phone location update naturally busts the cache and re-resolves
    the new grid cell. Returns (hourly_url, daily_url)."""
    cache_key = f"{lat},{lon}"
    cache = _load_grid_cache(local_kv)
    if cache.get("key") == cache_key and cache.get("hourly") and cache.get("daily"):
        return cache["hourly"], cache["daily"]
    points = get_json(f"https://api.weather.gov/points/{lat},{lon}")
    props = points["properties"]
    hourly, daily = props["forecastHourly"], props["forecast"]
    _save_grid_cache({"key": cache_key, "hourly": hourly, "daily": daily}, local_kv)
    return hourly, daily


def _to_f(temp, unit):
    return round(temp * 9 / 5 + 32) if unit == "C" else round(temp)


def _today_high_low(daily_periods, today_date):
    """The daily forecast alternates day/night 12h periods. Matches
    periods against [today_date] via each period's real startTime rather
    than just taking "whichever daytime/nighttime period comes first" --
    that used to silently return TOMORROW's high once today's daytime
    period had already passed (e.g. called in the evening, when the first
    daytime period left in the response is tomorrow's), mislabeling it as
    today's (confirmed 2026-07-13)."""
    todays = [p for p in daily_periods if (p.get("startTime") or "")[:10] == today_date.isoformat()]
    high = next((p for p in todays if p.get("isDaytime")), None)
    low = next((p for p in todays if not p.get("isDaytime")), None)
    high_f = _to_f(high["temperature"], high.get("temperatureUnit", "F")) if high else None
    low_f = _to_f(low["temperature"], low.get("temperatureUnit", "F")) if low else None
    return high_f, low_f


class Weather:
    """Current conditions from NWS. Built over `get_json(url) -> dict` (see
    `fetch_json`), the `local_kv` that holds the forecast-grid cache and the
    static fallback location in `settings` (WeatherSettings)."""

    def __init__(self, *, get_json, local_kv, settings):
        self._get_json = get_json
        self._local_kv = local_kv
        self._settings = settings

    def current(self, now, *, state):
        """Current conditions at the resolved location (see _resolve_location):
        {"temp_f", "high_f", "low_f", "condition"}, or None if unconfigured or
        the NWS API is unreachable -- best-effort, same as every other
        external-data pull in gather.py (a weather outage must not take down
        the whole briefing). [now] is only used to pin "today" for the
        high/low lookup -- see _today_high_low."""
        resolved = _resolve_location(state, self._settings)
        if not resolved:
            return None
        try:
            hourly_url, daily_url = _forecast_urls(*resolved, self._local_kv, self._get_json)
            hourly = self._get_json(hourly_url)["properties"]["periods"]
            daily = self._get_json(daily_url)["properties"]["periods"]
            now_period = hourly[0]
            temp_f = _to_f(now_period["temperature"], now_period.get("temperatureUnit", "F"))
            high_f, low_f = _today_high_low(daily, now.date())
            condition = now_period.get("shortForecast") or (daily[0].get("shortForecast") if daily else None)
            return {"temp_f": temp_f, "high_f": high_f, "low_f": low_f, "condition": condition}
        except Exception:
            return None
