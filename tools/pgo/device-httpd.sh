# Serves the pages of tools/pgo/train and tools/pgo/measure from the device itself, for hosts whose adb server cannot
# reach the scripts' own server (adb reverse connects to the adb server's host, e.g. from a container):
#   toybox nc -L -p <port> sh device-httpd.sh <root> <posts>
# nc runs it for each connection, with the connection on stdin and stdout. It answers one request, HTTP/1.0: GET
# serves the files under <root>, POST appends its path and body as a line to <posts>, which the scripts read for the
# scores and events that the pages post.

root=$1
posts=$2
cr=$(printf '\r')

read -r method target version || exit 0
length=0
range=
while IFS= read -r line; do
    line=${line%"$cr"}
    [ -z "$line" ] && break
    case $line in
    [Cc]ontent-[Ll]ength:*)
        length=${line#*:}
        length=${length# }
        ;;
    [Rr]ange:*bytes=*)
        range=${line#*bytes=}
        ;;
    esac
done

reply() {
    printf 'HTTP/1.0 %s\r\nConnection: close\r\nCache-Control: no-store\r\n' "$1"
}

if [ "$method" = POST ]; then
    body=$(head -c "$length")
    printf '%s %s\n' "${target%%\?*}" "$body" >>"$posts"
    reply "204 No Content"
    printf '\r\n'
    exit 0
fi

path=${target%%\?*}
case $path in
*..*)
    reply "403 Forbidden"
    printf '\r\n'
    exit 0
    ;;
esac
file=$root$(printf '%s' "$path" | sed 's/%20/ /g')
[ -d "$file" ] && file=${file%/}/index.html
if [ ! -f "$file" ]; then
    reply "404 Not Found"
    printf 'Content-Length: 0\r\n\r\n'
    exit 0
fi

case $file in
*.html) type="text/html; charset=utf-8" ;;
*.js | *.mjs) type="text/javascript; charset=utf-8" ;;
*.css) type="text/css; charset=utf-8" ;;
*.json) type="application/json" ;;
*.svg) type="image/svg+xml" ;;
*.png) type="image/png" ;;
*.jpg | *.jpeg) type="image/jpeg" ;;
*.gif) type="image/gif" ;;
*.webp) type="image/webp" ;;
*.ttf) type="font/ttf" ;;
*.woff2) type="font/woff2" ;;
*.wasm) type="application/wasm" ;;
*.mp4) type="video/mp4" ;;
*.webm) type="video/webm" ;;
*.txt | *.md) type="text/plain; charset=utf-8" ;;
*) type="application/octet-stream" ;;
esac

size=$(stat -c %s "$file")
# One range, bytes=<first>-[<last>]: media players ask for the end of a file, where WebM keeps its index.
first=${range%%-*}
last=${range#*-}
case $first in
'' | *[!0-9]*) first= ;;
esac
if [ -n "$first" ] && [ "$first" -lt "$size" ]; then
    case $last in
    '' | *[!0-9]*) last=$((size - 1)) ;;
    esac
    [ "$last" -ge "$size" ] && last=$((size - 1))
    reply "206 Partial Content"
    printf 'Accept-Ranges: bytes\r\nContent-Type: %s\r\nContent-Range: bytes %s-%s/%s\r\n' \
        "$type" "$first" "$last" "$size"
    printf 'Content-Length: %s\r\n\r\n' "$((last - first + 1))"
    [ "$method" = HEAD ] || tail -c +$((first + 1)) "$file" | head -c $((last - first + 1))
    exit 0
fi
reply "200 OK"
printf 'Accept-Ranges: bytes\r\nContent-Type: %s\r\nContent-Length: %s\r\n\r\n' "$type" "$size"
[ "$method" = HEAD ] || cat "$file"
