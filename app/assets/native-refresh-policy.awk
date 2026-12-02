BEGIN {
    uiApps["com.android.launcher"] = 1
    uiApps["com.coloros.assistantscreen"] = 1
    uiApps["com.android.systemui"] = 1
    camera = "com.oplus.camera"
    morphe = "app.morphe.android.youtube"
}

function read_attributes(tag,    rest, pair, equal, name, value) {
    split("", attributes)
    split("", names)
    split("", pairs)
    split("", valueStarts)
    attributeCount = 0

    match(tag, /^<[[:alpha:]_][[:alnum:]_.:-]*/)
    tagStart = substr(tag, 1, RLENGTH)
    rest = substr(tag, RLENGTH + 1)
    while (match(rest, /^[[:space:]]+[[:alpha:]_:][[:alnum:]_.:-]*[[:space:]]*=[[:space:]]*("[^"]*"|'[^']*')/)) {
        pair = substr(rest, 1, RLENGTH)
        rest = substr(rest, RLENGTH + 1)
        equal = index(pair, "=")
        name = substr(pair, 1, equal - 1)
        gsub(/[[:space:]]/, "", name)
        if (name in attributes) {
            return 0
        }

        value = substr(pair, equal + 1)
        sub(/^[[:space:]]*/, "", value)
        attributes[name] = substr(value, 2, length(value) - 2)
        names[++attributeCount] = name
        pairs[attributeCount] = pair
        valueStarts[attributeCount] = length(pair) - length(value) + 1
    }
    tagEnd = rest
    return rest ~ /^[[:space:]]*\/?>$/
}

function replace_attributes(changes,    result, i, name, pair) {
    result = tagStart
    for (i = 1; i <= attributeCount; i++) {
        name = names[i]
        pair = pairs[i]
        if (name in changes) {
            pair = substr(pair, 1, valueStarts[i]) changes[name] substr(pair, length(pair), 1)
            delete changes[name]
        }
        result = result pair
    }
    for (name in changes) {
        result = result " " name "=\"" changes[name] "\""
    }
    return result tagEnd
}

function high_mode(value, target, onlyFrom,    rates, count, i, result) {
    if (value !~ /^[0-9]+(-[0-9]+)+$/) {
        return ""
    }
    count = split(value, rates, "-")
    if (count < 4) {
        return ""
    }
    if (onlyFrom != "" && rates[4] != onlyFrom) {
        return value
    }

    rates[4] = target
    result = rates[1]
    for (i = 2; i <= count; i++) {
        result = result "-" rates[i]
    }
    return result
}

function patch_config(    changes, rates) {
    rates = high_mode(attributes["defaultRateId"], "7")
    if (rates == "" || attributes["maxrefreshsettings"] !~ /^[0-9]+$/) {
        return ""
    }

    changes["defaultRateId"] = rates
    changes["maxrefreshsettings"] = "7"
    if (!("defaultMaxRate" in attributes) ||
        (attributes["defaultMaxRate"] ~ /^[0-9]+(\.[0-9]+)?$/ && attributes["defaultMaxRate"] + 0 < 165)) {
        changes["defaultMaxRate"] = "165"
    }
    return replace_attributes(changes)
}

function patch_item(tag,    pkg, changes, rates) {
    pkg = attributes["package"]
    if (attributes["activity"] != "") {
        return tag
    }

    if (pkg in uiApps) {
        rates = high_mode(attributes["rateId"], "7", "3")
        if (rates != "") {
            changes["rateId"] = rates
        }
    } else if (pkg == camera) {
        cameraItem = 1
        rates = high_mode(attributes["rateId"], "3")
        if (rates != "") {
            changes["rateId"] = rates
            changes["enableWinOverride"] = "false"
        }
    } else if (pkg == morphe) {
        morpheItem = 1
    } else if (pkg == "com.google.android.youtube" && high_mode(attributes["rateId"], "3") != "") {
        # Apply the vendor YouTube rule to Morphe when the vendor has no rule for it
        changes["package"] = morphe
        morpheRule = replace_attributes(changes)
        sub(/[[:space:]]*\/?>$/, " />", morpheRule)
        return tag
    }
    return replace_attributes(changes)
}

{
    xml = xml $0 "\n"
}

END {
    copied = offset = 1
    while ((relative = index(substr(xml, offset), "<")) != 0) {
        start = offset + relative - 1
        tail = substr(xml, start)
        if (index(tail, "<!--") == 1) {
            finish = index(tail, "-->")
            if (!finish) exit 1
            offset = start + finish + 2
            continue
        }
        if (index(tail, "<?") == 1) {
            finish = index(tail, "?>")
            if (!finish) exit 1
            offset = start + finish + 1
            continue
        }
        if (index(tail, "<![CDATA[") == 1) {
            finish = index(tail, "]]>")
            if (!finish) exit 1
            offset = start + finish + 2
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
            if (depth-- == 1) rootEnd = start
            continue
        }
        if (depth == 0 && (++roots != 1 || name != "refresh_rate_config")) exit 1
        if (depth == 1 && (name == "config" || name == "item" || name == "cameraOverride")) {
            if (!read_attributes(tag)) exit 1
            updated = tag
            if (name == "config") {
                if (++configs != 1) exit 1
                updated = patch_config()
                if (updated == "") exit 1
            } else if (name == "item") {
                updated = patch_item(tag)
            } else if (attributes["package"] == camera) {
                cameraOverride = 1
            }

            if (updated != tag) {
                output = output substr(xml, copied, start - copied) updated
                copied = offset
            }
        }
        if (tag !~ /\/>$/) {
            elements[++depth] = name
        }
    }

    if (depth != 0 || configs != 1 || !rootEnd) exit 1
    printf "%s%s", output, substr(xml, copied, rootEnd - copied)
    if (!cameraOverride) {
        printf "  <cameraOverride package=\"%s\" />\n", camera
    }
    if (!cameraItem) {
        printf "  <item package=\"%s\" rateId=\"2-2-2-3\" enableWinOverride=\"false\" />\n", camera
    }
    if (morpheRule != "" && !morpheItem) {
        printf "  %s\n", morpheRule
    }
    printf "%s", substr(xml, rootEnd)
}
