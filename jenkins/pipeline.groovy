pipeline {
    agent any  // 选择 Jenkins 代理节点（可指定具体节点，如 agent { node { label 'build-node' } }）

    // 参数化构建：部署前输入新版本号，可选是否自动切换流量（默认自动）
    parameters {
        string(
                name: 'TARGET_VERSION',
                description: '部署的应用版本号（例：v2.0.0）',
                defaultValue: 'v1.0.0',
                trim: true
        )
        booleanParam(
                name: 'AUTO_SWITCH_TRAFFIC',
                description: '部署成功后是否自动切换流量（true=自动，false=仅部署不切换）',
                defaultValue: true
        )
        booleanParam(
                name: 'SKIP_BUILD',
                description: '是否跳过编译打包（已手动上传 jar 包时启用）',
                defaultValue: false
        )
    }

    // 环境变量配置（与服务器端 .env 保持一致）
    environment {
        // 应用基础配置
        APP_NAME = 'springboot-demo'
        JAR_NAME = 'springboot-demo-1.0.jar'  // 打包后的 jar 名称
        DOCKER_IMAGE = "local/${APP_NAME}:${params.TARGET_VERSION}"  // 镜像名（含版本）

        // 服务器配置（与 Jenkins 全局 SSH 配置一致）
        SSH_SERVER_NAME = 'springboot-deploy-server'  // Jenkins 全局配置的 SSH 服务器名称
        SERVER_WORK_DIR = '/springboot-bluegreen'  // 服务器端部署根目录
        SCRIPTS_DIR = "${SERVER_WORK_DIR}/scripts"  // 服务器端脚本目录
        APP_DIR = "${SERVER_WORK_DIR}/app"  // 服务器端应用目录

        // 健康检查配置
        HEALTH_CHECK_URL = "http://${env.SSH_SERVER_HOST}:80/actuator/health"  // 服务器健康检查地址（需替换 SSH_SERVER_HOST 为实际 IP）
        HEALTH_CHECK_RETRY = 10  // 健康检查重试次数
        HEALTH_CHECK_INTERVAL = 5  // 重试间隔（秒）
    }

    stages {
        // 阶段 1：拉取代码（Git 仓库）
        stage('拉取代码') {
            when {
                expression { !params.SKIP_BUILD }
            }
            steps {
                echo "=== 拉取代码（版本：${params.TARGET_VERSION}）==="
                git(
                        url: 'https://github.com/your-repo/springboot-demo.git',  // 替换为你的代码仓库地址
                        branch: 'main',  // 替换为你的分支
                        credentialsId: 'git-credentials',  // Jenkins 配置的 Git 凭证 ID（可选，公开仓库无需）
                        clean: true  // 拉取前清理工作区
                )
                script {
                    echo "代码拉取完成，当前工作区：${env.WORKSPACE}"
                }
            }
        }

        // 阶段 2：编译打包（Maven）
        stage('编译打包') {
            when {
                expression { !params.SKIP_BUILD }
            }
            steps {
                echo "=== 编译打包 SpringBoot 项目 ==="
                withMaven(
                        maven: 'maven-3.8.6',  // Jenkins 全局配置的 Maven 名称
                        mavenSettingsConfig: '',  // 可选，Maven settings.xml 配置 ID
                        mavenLocalRepo: '.m2/repository'
                ) {
                    sh """
                        cd ${env.WORKSPACE}
                        mvn clean package -Dmaven.test.skip=true -Dversion=${params.TARGET_VERSION}
                    """
                }
                script {
                    // 验证 jar 包是否存在
                    def jarPath = "${env.WORKSPACE}/target/${JAR_NAME}"
                    if (!fileExists(jarPath)) {
                        error "编译打包失败：未找到 ${jarPath}"
                    }
                    echo "编译打包完成，jar 包路径：${jarPath}"
                }
            }
        }

        // 阶段 3：构建 Docker 镜像（本地构建，可选；也可在服务器构建）
        stage('构建 Docker 镜像') {
            when {
                expression { !params.SKIP_BUILD }
            }
            steps {
                echo "=== 构建 Docker 镜像（${DOCKER_IMAGE}）==="
                script {
                    // 复制 Dockerfile 到工作区（若代码中已包含，可跳过）
                    sh "cp ${SERVER_WORK_DIR}/app/Dockerfile ${env.WORKSPACE}/Dockerfile"  // 从服务器拉取 Dockerfile 到本地（或直接在代码中包含）

                    // 构建镜像
                    sh """
                        cd ${env.WORKSPACE}
                        docker build -t ${DOCKER_IMAGE} \
                            --build-arg JAR_NAME=${JAR_NAME} \
                            --build-arg CONTAINER_PORT=8080 .
                    """
                    echo "Docker 镜像构建完成：${DOCKER_IMAGE}"
                }
            }
        }

        // 阶段 4：推送镜像/上传 jar 包到服务器
        stage('推送资源到服务器') {
            steps {
                echo "=== 推送资源到部署服务器 ==="
                script {
                    if (params.SKIP_BUILD) {
                        // 跳过构建时，仅验证服务器 jar 包是否存在
                        sshCommand(
                                sshServer: SSH_SERVER_NAME,
                                command: "if [ ! -f ${APP_DIR}/target/${JAR_NAME} ]; then echo '错误：服务器未找到 jar 包'; exit 1; fi",
                                failOnError: true
                        )
                        echo "已跳过构建，使用服务器现有 jar 包"
                    } else {
                        // 方式 1：上传 jar 包到服务器（推荐，避免镜像传输）
                        echo "上传 jar 包到服务器 ${APP_DIR}/target/"
                        sshPut(
                                sshServer: SSH_SERVER_NAME,
                                from: "${env.WORKSPACE}/target/${JAR_NAME}",
                                to: "${APP_DIR}/target/${JAR_NAME}",
                                override: true  // 覆盖现有文件
                        )

                        // 方式 2：推送 Docker 镜像到服务器（需服务器支持 Docker 镜像接收，如 Harbor 或直接传输）
                        // 若用此方式，需在服务器启动 Docker Registry，或使用 docker save/load 传输
                        // sh "docker save ${DOCKER_IMAGE} | ssh ${SSH_SERVER_USER}@${SSH_SERVER_HOST} 'docker load'"
                    }
                }
            }
        }

        // 阶段 5：远程执行部署脚本（服务器端）
        stage('远程部署应用') {
            steps {
                echo "=== 远程部署应用（版本：${params.TARGET_VERSION}）==="
                script {
                    // 拼接部署命令（根据 AUTO_SWITCH_TRAFFIC 决定是否切换流量）
                    def deployCmd = ""
                    if (params.AUTO_SWITCH_TRAFFIC) {
                        deployCmd = "cd ${SCRIPTS_DIR} && ./deploy.sh ${params.TARGET_VERSION}"
                    } else {
                        // 仅部署不切换流量：修改 deploy.sh，添加 --no-switch 参数（需服务器端脚本支持）
                        deployCmd = "cd ${SCRIPTS_DIR} && ./deploy.sh ${params.TARGET_VERSION} --no-switch"
                    }

                    // 远程执行部署脚本
                    sshCommand(
                            sshServer: SSH_SERVER_NAME,
                            command: deployCmd,
                            failOnError: true,
                            verbose: true  // 输出远程执行日志
                    )
                    echo "应用部署完成，是否切换流量：${params.AUTO_SWITCH_TRAFFIC}"
                }
            }
        }

        // 阶段 6：验证部署结果
        stage('验证部署结果') {
            when {
                expression { params.AUTO_SWITCH_TRAFFIC }
            }
            steps {
                echo "=== 验证部署结果（健康检查）==="
                script {
                    def healthOk = false
                    for (int i = 1; i <= HEALTH_CHECK_RETRY; i++) {
                        try {
                            def response = httpRequest(
                                    url: HEALTH_CHECK_URL,
                                    timeout: 10,
                                    failOnError: false,
                                    consoleLogResponseBody: true
                            )
                            if (response.status == 200 && response.content.contains('"status":"UP"')) {
                                healthOk = true
                                break
                            }
                        } catch (Exception e) {
                            echo "健康检查失败（第 ${i} 次）：${e.message}"
                        }
                        sleep(time: HEALTH_CHECK_INTERVAL, unit: 'SECONDS')
                    }

                    if (!healthOk) {
                        error "部署验证失败：健康检查超时（${HEALTH_CHECK_RETRY} 次重试）"
                    }
                    echo "部署验证通过：应用健康状态正常"
                }
            }
        }

        // 阶段 7：清理旧资源（可选）
        stage('清理旧资源') {
            steps {
                echo "=== 清理旧 Docker 镜像和容器 ==="
                sshCommand(
                        sshServer: SSH_SERVER_NAME,
                        command: """
                        # 清理超过 7 天的旧镜像（保留当前版本和激活环境镜像）
                        docker images --filter "reference=local/${APP_NAME}:*" --filter "before=local/${APP_NAME}:${params.TARGET_VERSION}" --format '{{.Repository}}:{{.Tag}}' | xargs -r docker rmi
                        # 清理已停止的旧容器
                        docker ps -a --filter "name=${APP_NAME}-" --filter "status=exited" --format '{{.Names}}' | xargs -r docker rm
                    """,
                        failOnError: false  // 清理失败不影响部署结果
                )
                echo "旧资源清理完成"
            }
        }
    }

    // 后置处理：部署成功/失败通知 + 自动回滚
    post {
        success {
            echo "=== 部署成功！==="
            echo "应用版本：${params.TARGET_VERSION}"
            echo "访问地址：http://${env.SSH_SERVER_HOST}"
            // 可选：发送通知（邮件、企业微信、Slack 等）
            // emailext(to: 'admin@example.com', subject: "部署成功：${APP_NAME} ${params.TARGET_VERSION}", body: "部署成功，访问地址：http://${env.SSH_SERVER_HOST}")
        }
        failure {
            echo "=== 部署失败！触发自动回滚 ==="
            script {
                // 远程执行回滚脚本
                sshCommand(
                        sshServer: SSH_SERVER_NAME,
                        command: "cd ${SCRIPTS_DIR} && ./rollback.sh",
                        failOnError: false
                )
                echo "自动回滚执行完成，请验证服务状态"
                // 发送失败通知
                // emailext(to: 'admin@example.com', subject: "部署失败：${APP_NAME} ${params.TARGET_VERSION}", body: "部署失败，已触发自动回滚")
            }
        }
        always {
            echo "=== 部署流程结束 ==="
            // 清理 Jenkins 工作区（可选）
            cleanWs(deleteDirs: true, cleanWhenFailure: true)
        }
    }
}