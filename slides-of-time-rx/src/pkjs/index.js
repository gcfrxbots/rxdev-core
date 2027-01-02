var configHtml = require('./config_page');
var keys = require('message_keys');

var APP_VERSION = "1.0.0";
var STORAGE_VERSION = 8;

var current_watch = { platform: "basalt" };
var current_config = null;
var watch_token = "0";

var Base64 = {
  _keyStr: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=",
  encode: function(e) {
    var t = ""; var n, r, i, s, o, u, a; var f = 0;
    e = Base64._utf8_encode(e || "");
    while (f < e.length) {
      n = e.charCodeAt(f++); r = e.charCodeAt(f++); i = e.charCodeAt(f++);
      s = n >> 2; o = ((n & 3) << 4) | (r >> 4); u = ((r & 15) << 2) | (i >> 6); a = i & 63;
      if (isNaN(r)) { u = a = 64; } else if (isNaN(i)) { a = 64; }
      t = t + this._keyStr.charAt(s) + this._keyStr.charAt(o) + this._keyStr.charAt(u) + this._keyStr.charAt(a);
    }
    return t;
  },
  decode: function(e) {
    if (!e) return "";
    var t = ""; var n, r, i; var s, o, u, a; var f = 0;
    e = e.replace(/[^A-Za-z0-9\+\/\=]/g, "");
    while (f < e.length) {
      s = this._keyStr.indexOf(e.charAt(f++)); o = this._keyStr.indexOf(e.charAt(f++));
      u = this._keyStr.indexOf(e.charAt(f++)); a = this._keyStr.indexOf(e.charAt(f++));
      n = (s << 2) | (o >> 4); r = ((o & 15) << 4) | (u >> 2); i = ((u & 3) << 6) | a;
      t = t + String.fromCharCode(n);
      if (u != 64) t = t + String.fromCharCode(r);
      if (a != 64) t = t + String.fromCharCode(i);
    }
    return Base64._utf8_decode(t);
  },
  _utf8_encode: function(e) {
    e = e.replace(/\r\n/g, "\n"); var t = "";
    for (var n = 0; n < e.length; n++) {
      var r = e.charCodeAt(n);
      if (r < 128) t += String.fromCharCode(r);
      else if (r > 127 && r < 2048) { t += String.fromCharCode((r >> 6) | 192); t += String.fromCharCode((r & 63) | 128); }
      else { t += String.fromCharCode((r >> 12) | 224); t += String.fromCharCode(((r >> 6) & 63) | 128); t += String.fromCharCode((r & 63) | 128); }
    }
    return t;
  },
  _utf8_decode: function(e) {
    var t = ""; var n = 0; var r = 0, c2 = 0, c3 = 0;
    while (n < e.length) {
      r = e.charCodeAt(n);
      if (r < 128) { t += String.fromCharCode(r); n++; }
      else if (r > 191 && r < 224) { c2 = e.charCodeAt(n + 1); t += String.fromCharCode(((r & 31) << 6) | (c2 & 63)); n += 2; }
      else { c2 = e.charCodeAt(n + 1); c3 = e.charCodeAt(n + 2); t += String.fromCharCode(((r & 15) << 12) | ((c2 & 63) << 6) | (c3 & 63)); n += 3; }
    }
    return t;
  }
};

function isMonoPlatform(plat) {
  return plat === "aplite" || plat === "diorite" || plat === "flint";
}

function defaultConfig() {
  var lang = navigator.language || "en-US";
  var isUS = (lang === "en-US");
  return {
    storage_version: STORAGE_VERSION,
    row1: 0, row2: 2, row3: 3, row4: 1, row5: 0,
    splash1: "", splash2: Base64.encode("IT'S"), splash3: Base64.encode("TIME"), splash4: "", splash5: "",
    animation: 0,
    animationspeed: 150,
    disableanimation: 0,
    highlight: isMonoPlatform(current_watch.platform) ? 2 : 1,
    dateformat: (isUS || lang === "zh-CN") ? 1 : 0,
    tapping: 0,
    tappingtimeout: 5000,
    tempunit: isUS ? 1 : 0,
    location: "",
    btloss: 1,
    btlevel: 1,
    vibratehourly: 0,
    highlightcolor: "0000ff",
    tempupdateinterval: 30,
    tempcacheinterval: 60,
    expertoptions: 1,
    heartsappid: "",
    heartsupdateinterval: 30,
    heartsvibration: 4,
    btlossvibration: 1,
    btlevelvibration: 0,
    btreconnectvibration: 0,
    animationtype: 2,
    dndwhilecharging: 0,
    dndperiod: 0,
    dndstarthours: 0,
    dndstartminutes: 0,
    dndstartampm: "24",
    dndstophours: 6,
    dndstopminutes: 0,
    dndstopampm: "24",
    invertscreen: 0,
    skipsplashscreen: 0,
    btlossnoanimation: 0,
    hc2: "ff0000",
    dp: 50,
    tf: 0,
    ctz: 0,
    ctf: 1,
    skin: 0,
    ctz2: 0,
    ctf2: 0,
    hc3: "00ff00",
    cl: 0,
    fwd: (isUS || lang === "zh-CN") ? 0 : 6,
    ph: 0,
    ctd: 0,
    ctd2: 0,
    sr: 0,
    bf: 0,
    ss: 0,
    sc: 0,
    hu: 0,
    hi: 0,
    ho: 0,
    hs: 0,
    rv_c: 100,
    rv_m: 96,
    rv_e: 88,
    rs_c: 8,
    rs_m: 14,
    rs_e: 14
  };
}

function loadConfig() {
  var saved = null;
  try {
    saved = JSON.parse(localStorage.getItem(watch_token));
  } catch (err) {}
  if (!saved) {
    current_config = defaultConfig();
  } else {
    var def = defaultConfig();
    for (var k in def) {
      if (saved[k] === undefined) saved[k] = def[k];
    }
    saved.storage_version = STORAGE_VERSION;
    current_config = saved;
  }
}

function xhrGet(url, cb) {
  var xhr = new XMLHttpRequest();
  xhr.onload = function() {
    if (xhr.status >= 200 && xhr.status < 300) {
      cb(xhr.responseText);
    }
  };
  xhr.open("GET", url, true);
  xhr.send();
}

function fetchTempAtCoords(lat, lon) {
  var url = "https://api.open-meteo.com/v1/forecast?latitude=" + encodeURIComponent(lat) +
    "&longitude=" + encodeURIComponent(lon) + "&current=temperature_2m&temperature_unit=celsius";
  xhrGet(url, function(resp) {
    try {
      var data = JSON.parse(resp);
      if (data && data.current && typeof data.current.temperature_2m === "number") {
        var c100 = Math.round(data.current.temperature_2m * 100);
        var dict = {};
        dict[keys.APP_MSG_KEY_TEMPERATURE_VALUE] = c100;
        Pebble.sendAppMessage(dict);
      }
    } catch (err) {}
  });
}

function getWeather() {
  if (!current_config) return;
  if (current_config.location && current_config.location.trim().length > 0) {
    var gurl = "https://geocoding-api.open-meteo.com/v1/search?count=1&name=" +
      encodeURIComponent(current_config.location.trim());
    xhrGet(gurl, function(resp) {
      try {
        var d = JSON.parse(resp);
        if (d && d.results && d.results.length > 0) {
          fetchTempAtCoords(d.results[0].latitude, d.results[0].longitude);
        }
      } catch (err) {}
    });
  } else if (navigator.geolocation) {
    navigator.geolocation.getCurrentPosition(
      function(pos) { fetchTempAtCoords(pos.coords.latitude, pos.coords.longitude); },
      function() {},
      { timeout: 15000, maximumAge: 60000 }
    );
  }
}

function getHearts() {
  if (!current_config || !current_config.heartsappid) return;
  var id = current_config.heartsappid.trim();
  if (!id) return;
  xhrGet("https://appstore-api.rebble.io/api/v1/apps/id/" + encodeURIComponent(id), function(resp) {
    try {
      var d = JSON.parse(resp);
      var app = d && d.data && d.data[0];
      if (app && typeof app.hearts === "number") {
        var dict = {};
        dict[keys.APP_MSG_KEY_HEARTS_VALUE] = app.hearts;
        dict[keys.APP_MSG_KEY_HEARTS_LAST_UPDATE] = Math.floor(Date.now() / 1000);
        Pebble.sendAppMessage(dict);
      }
    } catch (err) {}
  });
}

function splashBytes(c) {
  var rows = [
    Base64.decode(c.splash1 || ""),
    Base64.decode(c.splash2 || ""),
    Base64.decode(c.splash3 || ""),
    Base64.decode(c.splash4 || ""),
    Base64.decode(c.splash5 || "")
  ];
  var out = [];
  for (var r = 0; r < 5; r++) {
    for (var col = 0; col < 4; col++) {
      out.push(col < rows[r].length ? rows[r].charCodeAt(col) : 0);
    }
  }
  return out;
}

function sendConfigToPebble(c) {
  var sh = parseInt(c.dndstarthours, 10) || 0;
  var eh = parseInt(c.dndstophours, 10) || 0;
  if (c.dndstartampm === "PM" && sh < 12) sh += 12;
  if (c.dndstartampm === "AM" && sh === 12) sh -= 12;
  if (c.dndstopampm === "PM" && eh < 12) eh += 12;
  if (c.dndstopampm === "AM" && eh === 12) eh -= 12;

  var d = {};
  d[keys.APP_MSG_KEY_TEMPERATURE_UNIT] = parseInt(c.tempunit, 10) || 0;
  d[keys.APP_MSG_KEY_BATTERY_ICON] = parseInt(c.btlevel, 10) || 0;
  d[keys.APP_MSG_KEY_BATTERY_VIBRATE] = parseInt(c.btlevelvibration, 10) || 0;
  d[keys.APP_MSG_KEY_BLUETOOTH_ICON] = parseInt(c.btloss, 10) || 0;
  d[keys.APP_MSG_KEY_BLUETOOTH_VIBRATE] = parseInt(c.btlossvibration, 10) || 0;
  d[keys.APP_MSG_KEY_ROWS_CONFIG] = [
    parseInt(c.row1, 10) || 0,
    parseInt(c.row2, 10) || 0,
    parseInt(c.row3, 10) || 0,
    parseInt(c.row4, 10) || 0,
    parseInt(c.row5, 10) || 0
  ];
  d[keys.APP_MSG_KEY_SPLASH_SCREEN] = splashBytes(c);
  d[keys.APP_MSG_KEY_ANIMATION_THRESHOLD] = parseInt(c.animation, 10) || 0;
  d[keys.APP_MSG_KEY_ANIMATION_SPEED] = parseInt(c.animationspeed, 10) || 150;
  d[keys.APP_MSG_KEY_DISABLE_ANIMATION_ON_LOW_BATTERY] = parseInt(c.disableanimation, 10) || 0;
  d[keys.APP_MSG_KEY_HIGHLIGHT_MODE] = parseInt(c.highlight, 10) || 0;
  d[keys.APP_MSG_KEY_DATE_FORMAT] = parseInt(c.dateformat, 10) || 0;
  d[keys.APP_MSG_KEY_TAPPING_EFFECT] = parseInt(c.tapping, 10) || 0;
  d[keys.APP_MSG_KEY_TAPPING_EFFECT_TIMEOUT] = parseInt(c.tappingtimeout, 10) || 5000;
  d[keys.APP_MSG_KEY_VIBRATE_HOURLY] = parseInt(c.vibratehourly, 10) || 0;
  d[keys.APP_MSG_KEY_HIGHLIGHT_COLOR] = parseInt("0x" + (c.highlightcolor || "0000ff"), 16);
  d[keys.APP_MSG_KEY_TEMPERATURE_UPDATE_INTERVAL] = parseInt(c.tempupdateinterval, 10) || 30;
  d[keys.APP_MSG_KEY_TEMPERATURE_CACHING_INTERVAL] = parseInt(c.tempcacheinterval, 10) || 60;
  d[keys.APP_MSG_KEY_HEARTS_UPDATE_INTERVAL] = parseInt(c.heartsupdateinterval, 10) || 30;
  d[keys.APP_MSG_KEY_HEARTS_VIBRATION_PATTERN] = parseInt(c.heartsvibration, 10) || 0;
  d[keys.APP_MSG_KEY_BLUETOOTH_RECONNECT_VIBRATE] = parseInt(c.btreconnectvibration, 10) || 0;
  d[keys.APP_MSG_KEY_ANIMATION_TYPE] = parseInt(c.animationtype, 10) || 0;
  d[keys.APP_MSG_KEY_NO_VIBE_CHARGING] = parseInt(c.dndwhilecharging, 10) || 0;
  d[keys.APP_MSG_KEY_NO_VIBE_PERIOD] = parseInt(c.dndperiod, 10) || 0;
  d[keys.APP_MSG_KEY_NO_VIBE_START_H] = sh;
  d[keys.APP_MSG_KEY_NO_VIBE_START_M] = parseInt(c.dndstartminutes, 10) || 0;
  d[keys.APP_MSG_KEY_NO_VIBE_STOP_H] = eh;
  d[keys.APP_MSG_KEY_NO_VIBE_STOP_M] = parseInt(c.dndstopminutes, 10) || 0;
  d[keys.APP_MSG_KEY_INVERT_SCREEN] = parseInt(c.invertscreen, 10) || 0;
  d[keys.APP_MSG_KEY_SKIP_SPLASH_SCREEN] = parseInt(c.skipsplashscreen, 10) || 0;
  d[keys.APP_MSG_KEY_BT_LOSS_NO_ANIMATION] = parseInt(c.btlossnoanimation, 10) || 0;
  d[keys.APP_MSG_KEY_TIMEZONE_OFFSET] = -new Date().getTimezoneOffset();
  d[keys.APP_MSG_KEY_HIGHLIGHT_COLOR_2] = parseInt("0x" + (c.hc2 || "ff0000"), 16);
  d[keys.APP_MSG_KEY_DITHER_PERCENT] = parseInt(c.dp, 10) || 50;
  d[keys.APP_MSG_KEY_TIME_FORMAT] = parseInt(c.tf, 10) || 0;
  d[keys.APP_MSG_KEY_CUSTOM_TIMEZONE_OFFSET] = parseInt(c.ctz, 10) || 0;
  d[keys.APP_MSG_KEY_CUSTOM_TIME_FORMAT] = parseInt(c.ctf, 10) || 0;
  d[keys.APP_MSG_KEY_SKIN] = parseInt(c.skin, 10) || 0;
  d[keys.APP_MSG_KEY_CUSTOM_TIMEZONE_2_OFFSET] = parseInt(c.ctz2, 10) || 0;
  d[keys.APP_MSG_KEY_CUSTOM_TIME_2_FORMAT] = parseInt(c.ctf2, 10) || 0;
  d[keys.APP_MSG_KEY_HIGHLIGHT_COLOR_3] = parseInt("0x" + (c.hc3 || "00ff00"), 16);
  d[keys.APP_MSG_KEY_CUSTOM_LANGUAGE] = parseInt(c.cl, 10) || 0;
  d[keys.APP_MSG_KEY_FIRST_WEEK_DAY] = parseInt(c.fwd, 10) || 0;
  d[keys.APP_MSG_KEY_PERMANENT_HINTS] = parseInt(c.ph, 10) || 0;
  var nowDate = new Date();
  var janOffset = new Date(nowDate.getFullYear(), 0, 1).getTimezoneOffset();
  var julOffset = new Date(nowDate.getFullYear(), 6, 1).getTimezoneOffset();
  d[keys.APP_MSG_KEY_ISDST] = nowDate.getTimezoneOffset() < Math.max(janOffset, julOffset) ? 1 : 0;
  d[keys.APP_MSG_KEY_CUSTOM_TIME_DST] = parseInt(c.ctd, 10) || 0;
  d[keys.APP_MSG_KEY_CUSTOM_TIME_2_DST] = parseInt(c.ctd2, 10) || 0;
  d[keys.APP_MSG_KEY_BATTERY_FORMAT] = parseInt(c.bf, 10) || 0;
  d[keys.APP_MSG_KEY_SANS_SERIF] = parseInt(c.ss, 10) || 0;
  d[keys.APP_MSG_KEY_DISPLAY_SIDE_COLS] = parseInt(c.sc, 10) || 0;
  d[keys.APP_MSG_KEY_HEALTH_UPDATE] = parseInt(c.hu, 10) || 0;
  d[keys.APP_MSG_KEY_HEALTH_UNITS] = parseInt(c.hi, 10) || 0;
  d[keys.APP_MSG_KEY_HEALTH_OVERFLOW] = parseInt(c.ho, 10) || 0;
  d[keys.APP_MSG_KEY_HEALTH_SLEEP] = parseInt(c.hs, 10) || 0;
  d[keys.APP_MSG_KEY_CENTER_ROW_VSIZE] = (c.rv_c !== undefined) ? parseInt(c.rv_c, 10) : 100;
  d[keys.APP_MSG_KEY_MID_ROW_VSIZE] = (c.rv_m !== undefined) ? parseInt(c.rv_m, 10) : 96;
  d[keys.APP_MSG_KEY_EDGE_ROW_VSIZE] = (c.rv_e !== undefined) ? parseInt(c.rv_e, 10) : 88;
  d[keys.APP_MSG_KEY_CENTER_ROW_VSPACE] = (c.rs_c !== undefined) ? parseInt(c.rs_c, 10) : 8;
  d[keys.APP_MSG_KEY_MID_ROW_VSPACE] = (c.rs_m !== undefined) ? parseInt(c.rs_m, 10) : 14;
  d[keys.APP_MSG_KEY_EDGE_ROW_VSPACE] = (c.rs_e !== undefined) ? parseInt(c.rs_e, 10) : 14;

  Pebble.sendAppMessage(d, function() {}, function() {
    setTimeout(function() { Pebble.sendAppMessage(d); }, 1000);
  });
}

function hasTempRow(c) {
  if (!c) return false;
  var rows = [c.row1, c.row2, c.row3, c.row4, c.row5];
  for (var i = 0; i < rows.length; i++) {
    var rv = parseInt(rows[i], 10);
    if (rv === 4 || rv === 7 || rv === 11 || rv === 15 || rv === 22) return true;
  }
  return false;
}

function hasHeartsRow(c) {
  if (!c) return false;
  var rows = [c.row1, c.row2, c.row3, c.row4, c.row5];
  for (var i = 0; i < rows.length; i++) {
    if (parseInt(rows[i], 10) === 14) return true;
  }
  return false;
}

function hasRxCoreRow(c) {
  if (!c) return false;
  var rows = [c.row1, c.row2, c.row3, c.row4, c.row5];
  for (var i = 0; i < rows.length; i++) {
    var rv = parseInt(rows[i], 10);
    if (rv >= 27 && rv <= 30) return true;
  }
  return false;
}

function fetchRxCoreData() {
  xhrGet("http://127.0.0.1:41937/sot-data", function(resp) {
    try {
      var d = JSON.parse(resp);
      if (!d) return;
      var dict = {};
      var any = false;
      if (d.has_foodvisor) {
        dict[keys.APP_MSG_KEY_FOODVISOR_KCAL] = parseInt(d.foodvisor_kcal, 10) || 0;
        any = true;
      }
      if (d.hl_stress && parseInt(d.hl_stress, 10) > 0) {
        dict[keys.APP_MSG_KEY_HL_STRESS] = parseInt(d.hl_stress, 10);
        any = true;
      }
      if (d.hl_resting_hr && parseInt(d.hl_resting_hr, 10) > 0) {
        dict[keys.APP_MSG_KEY_HL_RESTING_HR] = parseInt(d.hl_resting_hr, 10);
        any = true;
      }
      if (d.hl_sensitivity !== undefined) {
        dict[keys.APP_MSG_KEY_HL_SENSITIVITY] = parseInt(d.hl_sensitivity, 10) || 0;
        any = true;
      }
      if (any) {
        Pebble.sendAppMessage(dict, function() {}, function() {
          setTimeout(function() { Pebble.sendAppMessage(dict); }, 1000);
        });
      }
    } catch (err) {
      console.log("RxCore fetch error: " + err);
    }
  });
}

Pebble.addEventListener('ready', function() {
  if (Pebble.getActiveWatchInfo) {
    try { current_watch = Pebble.getActiveWatchInfo(); } catch (err) { current_watch = { platform: "basalt" }; }
  }
  if (Pebble.getWatchToken) {
    try { watch_token = Pebble.getWatchToken() || "0"; } catch (err) { watch_token = "0"; }
  }
  loadConfig();
  console.log("Slides of Time RX v" + APP_VERSION + " ready on " + current_watch.platform);
  if (hasTempRow(current_config)) getWeather();
  if (hasHeartsRow(current_config) && current_config.heartsappid) getHearts();
  if (hasRxCoreRow(current_config)) fetchRxCoreData();
});

Pebble.addEventListener('showConfiguration', function() {
  loadConfig();
  var bootstrap = "<script>window.__SOT_CONFIG__=" + JSON.stringify(current_config) +
    ";window.__SOT_WATCH__=" + JSON.stringify(current_watch) + ";</script>";
  var fullHtml = configHtml.replace("</head>", bootstrap + "</head>");
  Pebble.openURL("data:text/html;charset=utf-8," + encodeURIComponent(fullHtml));
});

Pebble.addEventListener('webviewclosed', function(e) {
  if (!e || !e.response) return;
  try {
    var cfg = JSON.parse(decodeURIComponent(e.response));
    cfg.storage_version = STORAGE_VERSION;
    localStorage.setItem(watch_token, JSON.stringify(cfg));
    var prevHearts = current_config ? current_config.heartsappid : "";
    current_config = cfg;
    sendConfigToPebble(cfg);
    if (prevHearts !== cfg.heartsappid) getHearts();
    if (hasTempRow(cfg)) getWeather();
    if (hasRxCoreRow(cfg)) setTimeout(fetchRxCoreData, 1200);
  } catch (err) {
    console.log("Config parse error: " + err);
  }
});

Pebble.addEventListener('appmessage', function(e) {
  if (!e || !e.payload) return;
  if (e.payload.APP_MSG_KEY_TEMPERATURE_VALUE !== undefined || e.payload[keys.APP_MSG_KEY_TEMPERATURE_VALUE] !== undefined) {
    getWeather();
  }
  if (e.payload.APP_MSG_KEY_HEARTS_VALUE !== undefined || e.payload[keys.APP_MSG_KEY_HEARTS_VALUE] !== undefined) {
    getHearts();
  }
  if (e.payload.APP_MSG_KEY_FOODVISOR_KCAL !== undefined || e.payload[keys.APP_MSG_KEY_FOODVISOR_KCAL] !== undefined) {
    fetchRxCoreData();
  }
});
