# Consumer rules merged into host apps that minify with R8.
#
# The SDK itself needs nothing kept: it uses no reflection or serialization
# (org.json and HttpURLConnection are framework classes, the WebView bridge is
# installed programmatically), and its activity entry point is kept via the
# merged manifest.
