// Every Friday 7 to 10 as well as the set's normal hours, except the third.
function hours(day) {
  if (day.weekday === "fri" && day.nth !== 3) {
    return day.normal.concat("07:00-10:00");
  }
  return day.normal;
}
