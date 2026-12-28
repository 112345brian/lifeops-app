// Every Friday 7 to 10 as well as the set's normal hours, except the third.
const fridays = rrulestr("DTSTART:20260101T000000Z\nRRULE:FREQ=MONTHLY;BYDAY=1FR,2FR,4FR,5FR");
function hours(day) {
  const date = new Date(day.date);
  if (fridays.between(date, date, true).length) return day.normal.concat("07:00-10:00");
}
