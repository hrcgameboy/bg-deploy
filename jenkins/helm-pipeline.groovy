pipeline {
    agent any  // 若 Jenkins 部署在 K8s 内，可指定 agent { kubernetes { yaml: 'agent-pod.yaml' } }

    // 参数化构建：自定义版本、镜像仓库、切换策略等
    parameters {
        string(
                name: 'APP_VERSION',
                description: '应用版本号（例：v2.0.0）',
                defaultValue: 'v1.0.0',
                trim: true
        )
        string(
                name: 'IMAGE_REPO',
                description: '镜像仓库地址（例：harbor.example.com/apps）',
                defaultValue: 'harbor.example.com/apps',
                trim: true
        )
        string(
                name: 'HELM_CHART_REPO',
                description: 'Helm Chart 仓库地址（本地 Chart 填本地路径，Git 仓库填 Git 地址）',
                defaultValue: 'https://github.com/your-repo/helm-bluegreen-charts.git',
                trim: true
        )
        string(
                name: 'HELM_CHART_NAME',
                description: 'Helm Chart 名称',
                defaultValue: 'springboot-bluegreen',
                trim: true
        )
        string(
                name: 'K8S_NAMESPACE',
                description: 'K8s 部署命名空间',
                defaultValue: 'springboot-demo',
                trim: true
        )
        string(
                name: 'RELEASE_NAME',
                description: 'Helm Release 名称',
                defaultValue: 'springboot-demo-release',
                trim: true
        )
        booleanParam(
                name: 'AUTO_SWITCH_TRAFFIC',
                description: '部署后是否自动切换流量（true=自动，false=仅部署不切换）',
                defaultValue: true
        )
        booleanParam(
                name: 'SKIP_BUILD',
                description: '是否跳过编译打包（已手动推送镜像时启用）',
                defaultValue: false
        )
    }

    // 环境变量配置（与 Helm Chart values.yaml 保持一致）
    environment {
        // 镜像配置
        DOCKER_IMAGE = "${params.IMAGE_REPO}/springboot-demo:${params.APP_VERSION}"  // 完整镜像地址（含版本）
        DOCKER_CREDENTIALS_ID = 'harbor-credentials'  // Jenkins 配置的镜像仓库凭证 ID
        // K8s/Helm 配置
        KUBECONFIG_CREDENTIALS_ID = 'k8s-kubeconfig'  // Jenkins 配置的 kubeconfig 凭证 ID
        HELM_CHART_DIR = "${env.WORKSPACE}/helm-charts"  // Helm Chart 本地目录
        // 健康检查配置
        INGRESS_HOST = 'demo.example.com'  // 与 Helm Chart 中 ingress.host 一致
        HEALTH_CHECK_URL = "http://${INGRESS_HOST}/actuator/health"  // 健康检查地址
        HEALTH_CHECK_RETRY = 15  // 健康检查重试次数
        HEALTH_CHECK_INTERVAL = 5  // 重试间隔（秒）
    }

    stages {
        // 阶段 1：拉取代码和 Helm Chart
        stage('拉取资源') {
            steps {
                echo "=== 拉取应用代码和 Helm Chart ==="
                script {
                    // 拉取应用代码（用于编译打包）
                    if (!params.SKIP_BUILD) {
                        git(
                                url: 'https://github.com/your-repo/springboot-demo.git',  // 应用代码仓库地址
                                branch: 'main',  // 应用分支
                                credentialsId: 'git-credentials',  // Git 凭证 ID（私有仓库需配置）
                                clean: true
                        )
                        echo "应用代码拉取完成，工作区：${env.WORKSPACE}"
                    }

                    // 拉取 Helm Chart（本地 Chart 可跳过，直接复制到工作区）
                    if (params.HELM_CHART_REPO.startsWith('http')) {
                        // 从 Git 仓库拉取 Chart
                        git(
                                url: params.HELM_CHART_REPO,
                                branch: 'main',
                                credentialsId: 'git-credentials',
                                localDir: env.HELM_CHART_DIR  // 拉取到指定目录
                        )
                    } else {
                        // 本地 Chart：复制到工作区（适用于 Chart 与代码同仓库）
                        sh "cp -r ${params.HELM_CHART_REPO} ${env.HELM_CHART_DIR}"
                    }
                    echo "Helm Chart 拉取完成，Chart 目录：${env.HELM_CHART_DIR}/${params.HELM_CHART_NAME}"
                }
            }
        }

        // 阶段 2：编译打包 SpringBoot 项目
        stage('编译打包') {
            when {
                expression { !params.SKIP_BUILD }
            }
            steps {
                echo "=== 编译打包 SpringBoot 项目（版本：${params.APP_VERSION}）==="
                withMaven(
                        maven: 'maven-3.8.6',  // Jenkins 全局配置的 Maven 名称
                        mavenSettingsConfig: 'maven-settings',  // 可选，Maven settings.xml 配置 ID
                        mavenLocalRepo: '.m2/repository'
                ) {
                    sh """
                        cd ${env.WORKSPACE}
                        mvn clean package -Dmaven.test.skip=true -Dversion=${params.APP_VERSION}
                    """
                }
                script {
                    // 验证 jar 包是否存在
                    def jarPath = "${env.WORKSPACE}/target/springboot-demo-${params.APP_VERSION}.jar"
                    if (!fileExists(jarPath)) {
                        error "编译打包失败：未找到 ${jarPath}"
                    }
                    echo "编译打包完成，jar 包路径：${jarPath}"
                }
            }
        }

        // 阶段 3：构建并推送 Docker 镜像
        stage('构建推送镜像') {
            when {
                expression { !params.SKIP_BUILD }
            }
            steps {
                echo "=== 构建 Docker 镜像：${env.DOCKER_IMAGE} ==="
                script {
                    // 登录镜像仓库
                    withCredentials([usernamePassword(
                            credentialsId: env.DOCKER_CREDENTIALS_ID,
                            usernameVariable: 'DOCKER_USERNAME',
                            passwordVariable: 'DOCKER_PASSWORD'
                    )]) {
                        sh """
                            docker login -u ${DOCKER_USERNAME} -p ${DOCKER_PASSWORD} ${params.IMAGE_REPO%%/*}
                        """
                    }

                    // 构建镜像（使用项目根目录的 Dockerfile）
                    sh """
                        cd ${env.WORKSPACE}
                        docker build -t ${env.DOCKER_IMAGE} \
                            --build-arg JAR_NAME=springboot-demo-${params.APP_VERSION}.jar \
                            --build-arg CONTAINER_PORT=8080 .
                    """

                    // 推送镜像到仓库
                    sh "docker push ${env.DOCKER_IMAGE}"
                    echo "Docker 镜像推送完成：${env.DOCKER_IMAGE}"

                    // 可选：清理本地镜像
                    sh "docker rmi ${env.DOCKER_IMAGE} || true"
                }
            }
        }

        // 阶段 4：K8s 命名空间准备
        stage('准备 K8s 命名空间') {
            steps {
                echo "=== 准备 K8s 命名空间：${params.K8S_NAMESPACE} ==="
                withCredentials([file(
                    credentialsId: env.KUBECONFIG_CREDENTIALS_ID,
                    variable: 'KUBECONFIG'
                )]) {
                    sh """
                        export KUBECONFIG=${KUBECONFIG}
                        # 检查命名空间是否存在，不存在则创建
                        if ! kubectl get namespace ${params.K8S_NAMESPACE} >/dev/null 2>&1; then
                            kubectl create namespace ${params.K8S_NAMESPACE}
                            echo "命名空间 ${params.K8S_NAMESPACE} 创建完成"
                        else
                            echo "命名空间 ${params.K8S_NAMESPACE} 已存在"
                        fi
                    """
                }
            }
        }

        // 阶段 5：Helm 部署（自动选色，部署到闲置环境）
        stage('Helm 部署应用') {
            steps {
                echo "=== Helm 部署应用（Release：${params.RELEASE_NAME}）==="
                script {
                    // Helm 部署命令（核心：动态传入镜像、版本、是否自动切换流量）
                    def helmDeployCmd = """
                        helm upgrade --install ${params.RELEASE_NAME} \
                            ${env.HELM_CHART_DIR}/${params.HELM_CHART_NAME} \
                            --namespace ${params.K8S_NAMESPACE} \
                            --set newVersion=${params.APP_VERSION} \
                            --set blue.image=${env.DOCKER_IMAGE} \
                            --set green.image=${env.DOCKER_IMAGE} \
                            --set service.autoSwitch=${params.AUTO_SWITCH_TRAFFIC} \
                            --set global.namespace=${params.K8S_NAMESPACE} \
                            --wait  # 等待 Deployment 就绪
                    """

                    // 执行 Helm 部署（使用 kubeconfig 凭证）
                    withCredentials([file(
                        credentialsId: env.KUBECONFIG_CREDENTIALS_ID,
                        variable: 'KUBECONFIG'
                    )]) {
                        sh """
                            export KUBECONFIG=${KUBECONFIG}
                            # 确保 Helm 已初始化（若未配置）
                            helm repo update
                            # 执行部署
                            ${helmDeployCmd}
                        """
                    }

                    echo "Helm 部署完成！Release 名称：${params.RELEASE_NAME}"
                    echo "是否自动切换流量：${params.AUTO_SWITCH_TRAFFIC}"
                }
            }
        }

        // 阶段 6：验证部署结果
        stage('验证部署结果') {
            when {
                expression { params.AUTO_SWITCH_TRAFFIC }
            }
            steps {
                echo "=== 验证部署结果（健康检查：${env.HEALTH_CHECK_URL}）==="
                script {
                    def healthOk = false
                    for (int i = 1; i <= env.HEALTH_CHECK_RETRY; i++) {
                        try {
                            // 健康检查（忽略 SSL 证书，若用 HTTPS 需添加 -k 参数）
                            def response = httpRequest(
                                url: env.HEALTH_CHECK_URL,
                                timeout: 10,
                                failOnError: false,
                                consoleLogResponseBody: true,
                                ignoreSslErrors: true  // 测试环境可启用，生产环境建议关闭
                            )
                            // 验证状态码和健康状态
                            if (response.status == 200 && response.content.contains('"status":"UP"')) {
                                // 额外验证版本是否正确（需应用返回版本信息）
                                def appResponse = httpRequest(url: "http://${env.INGRESS_HOST}", timeout: 10, failOnError: false)
                                if (appResponse.content.contains("Version: ${params.APP_VERSION}")) {
                                    healthOk = true
                                    break
                                }
                            }
                        } catch (Exception e) {
                            echo "健康检查失败（第 ${i} 次）：${e.message}"
                        }
                        sleep(time: env.HEALTH_CHECK_INTERVAL, unit: 'SECONDS')
                    }

                    if (!healthOk) {
                        error "部署验证失败：健康检查超时（${env.HEALTH_CHECK_RETRY} 次重试）或版本不匹配"
                    }
                    echo "部署验证通过：应用健康状态正常，版本：${params.APP_VERSION}"
                }
            }
        }

        // 阶段 7：清理旧资源（可选）
        stage('清理旧资源') {
            steps {
                echo "=== 清理 K8s 旧资源和 Helm 旧版本 ==="
                withCredentials([file(
                    credentialsId: env.KUBECONFIG_CREDENTIALS_ID,
                    variable: 'KUBECONFIG'
                )]) {
                    sh """
                        export KUBECONFIG=${KUBECONFIG}
                        # 清理 Helm 旧版本（保留最近 3 个版本）
                        helm history ${params.RELEASE_NAME} -n ${params.K8S_NAMESPACE} | awk 'NR>1 {print \$1}' | tail -n +4 | xargs -I {} helm uninstall ${params.RELEASE_NAME} --version {} -n ${params.K8S_NAMESPACE} || true
                        # 清理未使用的 Docker 镜像（集群内）
                        kubectl delete pods -n kube-system -l k8s-app=kubelet --force --grace-period=0 || true  # 仅示例，谨慎使用
                    """
                }
                echo "旧资源清理完成"
            }
        }
    }

    // 后置处理：部署成功/失败通知 + 自动回滚
    post {
        success {
            echo "=== 部署成功！==="
            echo "应用版本：${params.APP_VERSION}"
            echo "Helm Release：${params.RELEASE_NAME}（命名空间：${params.K8S_NAMESPACE}）"
            echo "访问地址：http://${env.INGRESS_HOST}"
            // 可选：发送通知（邮件、企业微信、Slack 等）
            // emailext(
            //     to: 'admin@example.com',
            //     subject: "【部署成功】${params.RELEASE_NAME} ${params.APP_VERSION}",
            //     body: "部署成功！\n版本：${params.APP_VERSION}\n访问地址：http://${env.INGRESS_HOST}\n命名空间：${params.K8S_NAMESPACE}"
            // )
        }
        failure {
            echo "=== 部署失败！触发自动回滚 ==="
            script {
                // 执行 Helm 回滚（回滚到上一个成功版本）
                withCredentials([file(
                    credentialsId: env.KUBECONFIG_CREDENTIALS_ID,
                    variable: 'KUBECONFIG'
                )]) {
                    sh """
                        export KUBECONFIG=${KUBECONFIG}
                        # 查看最近的成功版本
                        LAST_SUCCESS_VERSION=$(helm history ${params.RELEASE_NAME} -n ${params.K8S_NAMESPACE} | grep -E 'DEPLOYED|SUCCEEDED' | tail -n 1 | awk '{print \$1}')
                        if [ -n "\$LAST_SUCCESS_VERSION" ]; then
                            echo "回滚到版本：\$LAST_SUCCESS_VERSION"
                            helm rollback ${params.RELEASE_NAME} \$LAST_SUCCESS_VERSION -n ${params.K8S_NAMESPACE} --wait
                        else
                            echo "无可用回滚版本，卸载当前 Release"
                            helm uninstall ${params.RELEASE_NAME} -n ${params.K8S_NAMESPACE}
                        fi
                    """
                }
                echo "自动回滚执行完成，请验证服务状态"
                // 发送失败通知
                // emailext(
                //     to: 'admin@example.com',
                //     subject: "【部署失败】${params.RELEASE_NAME} ${params.APP_VERSION}",
                //     body: "部署失败！已触发自动回滚，请登录 Jenkins 查看日志详情"
                // )
            }
        }
        always {
            echo "=== 部署流程结束 ==="
            // 清理 Jenkins 工作区
            cleanWs(deleteDirs: true, cleanWhenFailure: true)
        }
    }
}