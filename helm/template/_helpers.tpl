{{/* 1. 应用通用标签（所有资源共享） */}}
{{- define "springboot-bluegreen.labels" -}}
app: {{ .Values.global.appName }}
chart: {{ .Chart.Name }}-{{ .Chart.Version | replace "+" "_" }}
release: {{ .Release.Name }}
heritage: {{ .Release.Service }}
{{- end -}}

{{/* 2. 探测当前激活环境（从 Service 的 selector.env 获取） */}}
{{- define "springboot-bluegreen.detect.activeEnv" -}}
{{- $serviceName := printf "%s-service" .Values.global.appName -}}
{{- $serviceNamespace := .Release.Namespace -}}
{{- /* 调用 K8s API 查询 Service 资源（需 rbac 权限） */}}
{{- $service := lookup "v1" "Service" $serviceNamespace $serviceName -}}
{{- /* 逻辑优先级：Service 存在 → 取 selector.env → 否则默认 blue */}}
{{- if $service -}}
  {{- $activeEnv := index $service.spec.selector "env" -}}
  {{- if and $activeEnv (or (eq $activeEnv "blue") (eq $activeEnv "green")) -}}
    {{- $activeEnv -}}
  {{- else -}}
    blue
  {{- end -}}
{{- else -}}
  blue  # 首次部署（Service 未创建）默认激活 blue
{{- end -}}
{{- end -}}

{{/* 3. 自动计算目标环境（闲置环境 = 与激活环境相反） */}}
{{- define "springboot-bluegreen.auto.targetEnv" -}}
{{- $activeEnv := include "springboot-bluegreen.detect.activeEnv" . -}}
{{- if eq $activeEnv "blue" -}}
  green
{{- else -}}
  blue
{{- end -}}
{{- end -}}

{{/* 4. 获取目标环境的完整配置（blue/green 的 values） */}}
{{- define "springboot-bluegreen.targetEnv.config" -}}
{{- $targetEnv := include "springboot-bluegreen.auto.targetEnv" . -}}
{{- if eq $targetEnv "blue" -}}
  {{- toYaml .Values.blue | nindent 2 -}}
{{- else -}}
  {{- toYaml .Values.green | nindent 2 -}}
{{- end -}}
{{- end -}}

{{/* 5. 获取激活环境的完整配置 */}}
{{- define "springboot-bluegreen.activeEnv.config" -}}
{{- $activeEnv := include "springboot-bluegreen.detect.activeEnv" . -}}
{{- if eq $activeEnv "blue" -}}
  {{- toYaml .Values.blue | nindent 2 -}}
{{- else -}}
  {{- toYaml .Values.green | nindent 2 -}}
{{- end -}}
{{- end -}}

{{/* 6. Service 选择器标签（根据 autoSwitch 决定是否自动切换） */}}
{{- define "springboot-bluegreen.service.selector" -}}
app: {{ .Values.global.appName }}
{{- if .Values.service.autoSwitch -}}
  env: {{ include "springboot-bluegreen.auto.targetEnv" . }}  # 自动切换到目标环境
{{- else -}}
  env: {{ include "springboot-bluegreen.detect.activeEnv" . }}  # 保持当前激活环境（手动切换）
{{- end -}}
{{- end -}}