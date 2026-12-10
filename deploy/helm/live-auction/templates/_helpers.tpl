{{- define "live-auction.fullname" -}}
{{- if contains .Chart.Name .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-%s" .Release.Name .Chart.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}

{{- define "live-auction.server.name" -}}
{{- printf "%s-server" (include "live-auction.fullname" .) | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "live-auction.gateway.name" -}}
{{- printf "%s-gateway" (include "live-auction.fullname" .) | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "live-auction.labels" -}}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version }}
app.kubernetes.io/part-of: live-auction
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end -}}

{{- define "live-auction.selector" -}}
app.kubernetes.io/instance: {{ .root.Release.Name }}
app.kubernetes.io/name: {{ .component }}
{{- end -}}

{{- define "live-auction.imageTag" -}}
{{- default .Chart.AppVersion .Values.imageTag -}}
{{- end -}}

{{/* Service name of the EMQX installed by the subchart (same naming as emqx.fullname). */}}
{{- define "live-auction.emqx.host" -}}
{{- if contains "emqx" .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-emqx" .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}

{{- define "live-auction.mqttUrl" -}}
{{- default (printf "tcp://%s:1883" (include "live-auction.emqx.host" .)) .Values.gateway.mqtt.url -}}
{{- end -}}

{{/* aeron:udp?endpoint=<host>:<port> plus the optional shared channel params. */}}
{{- define "live-auction.aeronChannel" -}}
{{- $params := .root.Values.aeron.channelParams -}}
aeron:udp?endpoint={{ .endpoint }}{{ if $params }}|{{ $params }}{{ end }}
{{- end -}}

{{- define "live-auction.securityContext" -}}
allowPrivilegeEscalation: false
readOnlyRootFilesystem: true
runAsNonRoot: true
capabilities:
  drop: ["ALL"]
{{- end -}}
