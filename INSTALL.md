# mcpm-fixed 安装/构建指南

## 痛点:`repo.papermc.io` 在国内/部分网络环境**连不上**

`mvn clean package` 在 16 分钟后报:

```
[ERROR] Could not transfer artifact io.papermc.paper:paper-api:jar:1.20.4-R0.1-20241030.192207-176
        from/to papermc (https://repo.papermc.io/repository/maven-public/): Connection reset
```

**这不是 mcpm 项目的问题** — PaperMC 官方 maven repo 经常被墙。`mvn` 会重试 5+ 次,每次
都卡住几分钟,最终失败,体验极差。

## 解决方案 A:离线 m2 缓存(推荐)

我在 sandbox 已经把 paper-api + 全部 transitive deps 缓存到 `m2 cache`,打包成
`mcpm-m2-papermc.tar.gz` (30MB)。解到你的 `~/.m2/repository` 即可:

```powershell
# 在 mcpm-fixed 项目目录:
# 1. 解压离线 m2 cache
tar -xzf mcpm-m2-papermc.tar.gz -C $env:USERPROFILE\.m2\repository

# 2. 用 -o 标志让 mvn 走 offline 模式 (不联网找新版本)
mvn clean package -o
```

`-o` 是关键,告诉 mvn 不要去 papermc.io 找新版本 — 用本地缓存。

## 解决方案 B:配 maven 镜像(settings.xml)

加 aliyun 镜像**只能镜像 maven central**,paper-api 仍然需要去 `repo.papermc.io`。
所以这个方案对 paper-api 无效,但能加速其他 deps:

```xml
<!-- ~/.m2/settings.xml -->
<settings>
  <mirrors>
    <mirror>
      <id>aliyun</id>
      <mirrorOf>central</mirrorOf>
      <url>https://maven.aliyun.com/repository/public</url>
    </mirror>
  </mirrors>
</settings>
```

## 解决方案 C:用本地 lib 目录(项目自带)

我已经把核心 deps(2MB paper-api + 184KB bungeecord-chat)打包进项目
`lib/` 目录(包含在 zip 里)。可以加 `<systemPath>` 引用,**不需要联网**:

```xml
<dependency>
  <groupId>io.papermc.paper</groupId>
  <artifactId>paper-api</artifactId>
  <version>1.20.4-R0.1-SNAPSHOT</version>
  <scope>provided</scope>
  <systemPath>${project.basedir}/lib/paper-api-1.20.4-R0.1-SNAPSHOT.jar</systemPath>
</dependency>
```

**问题**:transitive deps(guava, gson, adventure 等 50+ 个)也要同样处理,
代码量爆炸。**不推荐**。

## 推荐的组合

```powershell
# 一次性离线 m2 缓存
tar -xzf mcpm-m2-papermc.tar.gz -C $env:USERPROFILE\.m2\repository
# 然后正常 build
mvn clean package
```

首次 build 后本地 m2 有了 cache,后续 mvn 自动从 cache 拉,不再访问 papermc.io。

## 如果还有问题

1. **完全离线 build**: `mvn -o clean package` (强制 offline)
2. **检查 m2 缓存**: `ls ~/.m2/repository/io/papermc/paper/paper-api/1.20.4-R0.1-SNAPSHOT/`
   应该看到 `.jar` 文件
3. **清 m2 重新装**: `rm -rf ~/.m2/repository/io/papermc ~/.m2/repository/net/md-5` 然后重新解 tar

## jar 大小

- `target/mcpm-0.1.0.jar`: **~1.1MB** (含 GSON + JSOUP shade 后的 fat jar)
- `mcpm-m2-papermc.tar.gz`: **30MB** (paper-api 全部 transitive deps,首次 build 后可删)
- 部署到 Paper 服务端只需 `mcpm-0.1.0.jar`
EOF

# 把 m2 cache 也加到 zip
mkdir -p /workspace/mcpm-fixed/m2-offline
cp /workspace/mcpm-m2-papermc.tar.gz /workspace/work/mcpm-fixed/m2-offline/

ls -lh /workspace/work/mcpm-fixed/m2-offline/
ls -la /workspace/work/mcpm-fixed/INSTALL.md