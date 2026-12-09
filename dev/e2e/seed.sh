#!/bin/bash
D0="$(dirname "$0")"; B=$("$D0/tok.sh" bob); J='Content-Type: application/json'
for body in \
  '{"name":"Water the plants","description":"The ones by the window too","amount":0.05,"unit":"HOURS","basePoints":10,"cap":3,"curve":"LINEAR"}' \
  '{"name":"Empty the bins","amount":0.1,"unit":"HOURS","basePoints":15,"cap":3}' \
  '{"name":"Restock the tea","amount":2,"unit":"DAYS","basePoints":5,"cap":2}' \
  '{"name":"Clean the laser cutter lens","amount":1,"unit":"WEEKS","basePoints":40,"cap":3}' \
  '{"name":"Buy milk","amount":0.1,"unit":"HOURS","basePoints":8,"cap":2,"curve":"LINEAR","deadTimeSeconds":0,"fieldsSpec":"Use by: date required due\nBrand: choice(Tesco|Lidl|Other)"}'; do
  curl -s -o /dev/null -w "seed %{http_code}\n" -X POST ${APP_URL:-http://localhost:8080}/api/v1/tasks -H "Authorization: Bearer $B" -H "$J" -d "$body"
done
