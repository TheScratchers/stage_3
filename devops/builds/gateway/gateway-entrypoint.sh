#!/bin/sh
# Entrypoint of the gateway image (documents/cluster.md, section 8).
#
# consul-template renders the Nginx configuration from the passing search instances in Consul
# (CONSUL_HTTP_ADDR, default localhost:8500) of the design in DESIGN_TAG (default design-a), then
# starts Nginx and sends it SIGHUP (graceful reload) every time the rendered configuration changes.
# If Nginx exits, consul-template exits too and the restart policy restarts the gateway.
set -eu

: "${CONSUL_HTTP_ADDR:=localhost:8500}"
: "${DESIGN_TAG:=design-a}"
export CONSUL_HTTP_ADDR DESIGN_TAG

rm -f /etc/nginx/conf.d/default.conf
echo "[gateway] routing /api/* to the passing '$DESIGN_TAG' search instances of Consul at $CONSUL_HTTP_ADDR"
exec consul-template \
    -template "/etc/nginx/gateway.conf.ctmpl:/etc/nginx/conf.d/gateway.conf" \
    -wait "500ms:2s" \
    -exec "nginx -g 'daemon off;'" \
    -exec-reload-signal SIGHUP \
    -exec-kill-signal SIGQUIT
