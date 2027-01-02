import datetime

from lifeops import location, weather
from lifeops.settings import WeatherSettings

NOW = datetime.datetime(2026, 7, 13, 9, 0)

POINTS_RESPONSE = {
    "properties": {
        "forecastHourly": "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly",
        "forecast": "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast",
    }
}

HOURLY_RESPONSE = {
    "properties": {
        "periods": [
            {"temperature": 73, "temperatureUnit": "F", "shortForecast": "Cloudy"},
        ]
    }
}

DAILY_RESPONSE = {
    "properties": {
        "periods": [
            {"isDaytime": True, "startTime": "2026-07-13T06:00:00-04:00",
             "temperature": 85, "temperatureUnit": "F", "shortForecast": "Sunny"},
            {"isDaytime": False, "startTime": "2026-07-13T18:00:00-04:00",
             "temperature": 67, "temperatureUnit": "F", "shortForecast": "Clear"},
        ]
    }
}


CONFIGURED = WeatherSettings(lat="39.29", lon="-76.61", user_agent="lifeops-test")
UNCONFIGURED = WeatherSettings(lat="", lon="", user_agent="lifeops-test")


def _fake_get(responses):
    def _get(url):
        return responses[url]
    return _get


def _weather(get_json, local_kv, settings=CONFIGURED):
    return weather.Weather(get_json=get_json, local_kv=local_kv, settings=settings)


def test_current_returns_none_when_unconfigured(state, local_kv):
    def get(url):
        raise AssertionError("unconfigured weather must not call the network")

    assert _weather(get, local_kv, UNCONFIGURED).current(NOW, state=state) is None


def test_current_returns_temp_high_low_condition(state, local_kv):
    responses = {
        "https://api.weather.gov/points/39.29,-76.61": POINTS_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly": HOURLY_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast": DAILY_RESPONSE,
    }
    get = _fake_get(responses)

    out = _weather(get, local_kv).current(NOW, state=state)

    assert out == {"temp_f": 73, "high_f": 85, "low_f": 67, "condition": "Cloudy"}


def test_current_converts_celsius_to_fahrenheit(state, local_kv):
    hourly_c = {"properties": {"periods": [
        {"temperature": 23, "temperatureUnit": "C", "shortForecast": "Cloudy"},
    ]}}
    daily_c = {"properties": {"periods": [
        {"isDaytime": True, "startTime": "2026-07-13T06:00:00-04:00",
         "temperature": 29, "temperatureUnit": "C", "shortForecast": "Sunny"},
        {"isDaytime": False, "startTime": "2026-07-13T18:00:00-04:00",
         "temperature": 19, "temperatureUnit": "C", "shortForecast": "Clear"},
    ]}}
    responses = {
        "https://api.weather.gov/points/39.29,-76.61": POINTS_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly": hourly_c,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast": daily_c,
    }
    get = _fake_get(responses)

    out = _weather(get, local_kv).current(NOW, state=state)

    assert out == {"temp_f": 73, "high_f": 84, "low_f": 66, "condition": "Cloudy"}


def test_current_returns_none_on_api_error(state, local_kv):

    def _raise(url):
        raise ConnectionError("network down")
    get = _raise

    assert _weather(get, local_kv).current(NOW, state=state) is None


def test_forecast_urls_cached_to_disk_after_first_lookup(state, local_kv):
    calls = []

    def _get(url):
        calls.append(url)
        if url == "https://api.weather.gov/points/39.29,-76.61":
            return POINTS_RESPONSE
        if url == "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly":
            return HOURLY_RESPONSE
        return DAILY_RESPONSE
    get = _get

    _weather(get, local_kv).current(NOW, state=state)
    _weather(get, local_kv).current(NOW, state=state)

    # /points is only hit once across both calls -- the second run reuses
    # the cached forecast URLs instead of re-resolving the grid location.
    assert calls.count("https://api.weather.gov/points/39.29,-76.61") == 1


def test_forecast_urls_cache_invalidated_when_location_changes(state, local_kv):
    responses = {
        "https://api.weather.gov/points/39.29,-76.61": POINTS_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly": HOURLY_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast": DAILY_RESPONSE,
    }
    calls = []

    def _get(url):
        calls.append(url)
        return responses[url]
    get = _get
    _weather(get, local_kv).current(NOW, state=state)

    responses["https://api.weather.gov/points/40.71,-74.01"] = POINTS_RESPONSE
    _weather(get, local_kv, WeatherSettings(lat="40.71", lon="-74.01", user_agent="lifeops-test")).current(NOW, state=state)

    assert calls.count("https://api.weather.gov/points/40.71,-74.01") == 1


def test_phone_location_takes_priority_over_static_config(state, local_kv):
    """A fresh phone-reported fix must override the static WEATHER_LAT/LON,
    not just supplement it -- see weather._resolve_location."""
    location.set_location(40.71, -74.01, state=state)
    phone_points = {"properties": {
        "forecastHourly": "https://api.weather.gov/gridpoints/NYC/1,2/forecast/hourly",
        "forecast": "https://api.weather.gov/gridpoints/NYC/1,2/forecast",
    }}
    responses = {
        "https://api.weather.gov/points/40.71,-74.01": phone_points,
        "https://api.weather.gov/gridpoints/NYC/1,2/forecast/hourly": HOURLY_RESPONSE,
        "https://api.weather.gov/gridpoints/NYC/1,2/forecast": DAILY_RESPONSE,
    }
    get = _fake_get(responses)

    out = _weather(get, local_kv).current(NOW, state=state)

    assert out == {"temp_f": 73, "high_f": 85, "low_f": 67, "condition": "Cloudy"}


def test_falls_back_to_static_config_when_no_phone_location_reported(state, local_kv):
    responses = {
        "https://api.weather.gov/points/39.29,-76.61": POINTS_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly": HOURLY_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast": DAILY_RESPONSE,
    }
    get = _fake_get(responses)

    out = _weather(get, local_kv).current(NOW, state=state)

    assert out == {"temp_f": 73, "high_f": 85, "low_f": 67, "condition": "Cloudy"}


def test_evening_call_does_not_show_tomorrows_high_as_todays(state, local_kv):
    """Regression test for the exact bug found in code review 2026-07-13:
    _today_high_low used to just take "whichever daytime period comes
    first," which in the evening (today's daytime period already past) is
    TOMORROW's forecast, mislabeled as today's high."""
    evening_now = datetime.datetime(2026, 7, 13, 20, 0)
    daily_evening = {"properties": {"periods": [
        {"isDaytime": False, "startTime": "2026-07-13T18:00:00-04:00",
         "temperature": 64, "temperatureUnit": "F", "shortForecast": "Clear"},
        {"isDaytime": True, "startTime": "2026-07-14T06:00:00-04:00",
         "temperature": 90, "temperatureUnit": "F", "shortForecast": "Sunny"},
    ]}}
    responses = {
        "https://api.weather.gov/points/39.29,-76.61": POINTS_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast/hourly": HOURLY_RESPONSE,
        "https://api.weather.gov/gridpoints/OFFICE/1,2/forecast": daily_evening,
    }
    get = _fake_get(responses)

    out = _weather(get, local_kv).current(evening_now, state=state)

    # today's low (Tonight) is present; today's high is NOT (already
    # passed and not in the response) -- must not fall back to tomorrow's
    # 90 and call it today's high.
    assert out["low_f"] == 64
    assert out["high_f"] is None
