#!/bin/sh
# usage: tok.sh <user>  -> prints access token (dev realm, password grant)
curl -s http://localhost:8180/realms/hackspace/protocol/openid-connect/token \
  -d grant_type=password -d client_id=hackspace-points -d client_secret=dev-only-not-a-secret \
  -d username="$1" -d password="$1" -d scope=openid | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])'
