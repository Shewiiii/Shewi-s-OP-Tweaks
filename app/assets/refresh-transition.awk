# Raising defaultMaxRate alone leaves the vendor animation vote above the worker's request
function patch_config(tag,    result, rest, pair, equals, name, value, values) {
    result = "<config"
    rest = substr(tag, length(result) + 1)

    while (match(rest, /^[[:space:]]+[[:alpha:]_:][[:alnum:]_.:-]*[[:space:]]*=[[:space:]]*("[^"]*"|'[^']*')/)) {
        pair = substr(rest, 1, RLENGTH)
        rest = substr(rest, RLENGTH + 1)
        equals = index(pair, "=")
        name = substr(pair, 1, equals - 1)
        gsub(/[[:space:]]/, "", name)
        if (name in values) {
            return ""
        }

        value = substr(pair, equals + 1)
        sub(/^[[:space:]]*/, "", value)
        values[name] = substr(value, 2, length(value) - 2)
        if (name == "enableAppSwitchBoost" && values[name] == "true") {
            pair = substr(pair, 1, length(pair) - 5) "false" substr(value, length(value))
        }
        result = result pair
    }

    if (rest !~ /^[[:space:]]*\/?>$/ ||
        values["defaultRateId"] !~ /^[0-9]+-[0-9]+-[0-9]+-[0-9]+(-[0-9]+)*$/ ||
        values["maxrefreshsettings"] !~ /^[0-9]+$/ ||
        values["enableAppSwitchBoost"] !~ /^(true|false)$/) {
        return ""
    }
    return result rest
}

{
    xml = xml $0 "\n"
}

END {
    if (trailing_newline == "0") {
        xml = substr(xml, 1, length(xml) - 1)
    }

    offset = 1
    while ((relative = index(substr(xml, offset), "<")) != 0) {
        start = offset + relative - 1
        tail = substr(xml, start)
        if (index(tail, "<!--") == 1) {
            end = index(tail, "-->")
            if (!end) exit 1
            offset = start + end + 2
            continue
        }
        if (index(tail, "<?") == 1) {
            end = index(tail, "?>")
            if (!end) exit 1
            offset = start + end + 1
            continue
        }
        if (index(tail, "<![CDATA[") == 1) {
            end = index(tail, "]]>")
            if (!end) exit 1
            offset = start + end + 2
            continue
        }

        if (!match(tail, /^<\/?[[:alpha:]_][[:alnum:]_.:-]*([[:space:]]+("[^"]*"|'[^']*'|[^"'>])*)?\/?>/)) exit 1
        tag = substr(tail, 1, RLENGTH)
        offset = start + RLENGTH
        name = tag
        sub(/^<\/?/, "", name)
        sub(/[[:space:]\/>].*$/, "", name)

        if (tag ~ /^<\//) {
            if (depth < 1 || elements[depth] != name) exit 1
            if (depth-- == 1) rootClosed = 1
            continue
        }
        if (depth == 0 && (++roots != 1 || name != "refresh_rate_config")) exit 1
        if (depth == 1 && name == "config") {
            if (++configs != 1) exit 1
            patched = patch_config(tag)
            if (patched == "") exit 1
            configStart = start
            configEnd = offset
        }
        if (tag !~ /\/>$/) {
            elements[++depth] = name
        }
    }

    if (depth != 0 || configs != 1 || !rootClosed) exit 1
    printf "%s%s%s", substr(xml, 1, configStart - 1), patched, substr(xml, configEnd)
}

