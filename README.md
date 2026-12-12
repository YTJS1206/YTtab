# YTtab

Minecraft 服务端 Tab 列表插件：一个 jar 同时提供性能/区域占位符和自带的 Tab 列表显示
（页头页脚、玩家列表名、侧边计分板、Boss 血条），支持 Paper / Folia / Leaves，
1.21.1 到 26.3 通用。

英文版在分支 en。

## 功能

- 性能占位符：TPS、MSPT、Ping、内存、在线人数、运行时长、日期、时间、世界名、欢迎语
- 区域占位符：玩家所在区域的 MSPT、TPS、负载、区域编号（走 YTFoliaTab 接口，没有 YTFolia 时不影响其他功能）
- 动画占位符：%yttab_animation:动画名%，按 config.yml 里的帧序列循环播放，支持 RGB 颜色
- 自带显示：Tab 页头/页脚、玩家列表名格式、侧边计分板、Boss 血条，全部支持占位符和动画
- 与 TAB 插件共存：检测到 TAB 时自动停用自带显示，只注册 %yttab_% 占位符；执行 /tab reload 后自动补注册
- PlaceholderAPI 扩展：装了 PAPI 时，所有 YTtab 占位符都能在别的地方使用

## 兼容性

| 项目 | 说明 |
| --- | --- |
| 服务端 | Paper、Folia、Leaves |
| Minecraft | 1.21.1 到 26.3，单 jar |
| Java | 17 及以上（编译用 21） |
| 软依赖 | PlaceholderAPI、TAB，都不装也能用 |

Folia 下与玩家相关的操作都排到玩家所在区域线程执行，不会跨区域直接改玩家数据。

## 安装

1. 把 YTtab-Paper-Folia-1.21.1-26.3-zh.jar 放进 plugins 目录。
2. 启动服务端；如果用的是 YTFolia 26.3，可以直接 /plugins reload 加载，不用重启。
3. 修改 plugins/YTtab/config.yml，执行 /yttab reload 生效。

## 两种用法

1. 不装 TAB（推荐，YTtab 全包）：只放 YTtab.jar，删掉 plugins/TAB.jar，由 YTtab 自己显示 Tab 列表，
   配置在 config.yml 的 display 段。
2. 继续用 TAB：YTtab 检测到 TAB 后自动停用自己的显示，只负责注册 %yttab_% 占位符；
   /tab reload 之后 YTtab 会自动补注册，占位符不会变回原始文本。

装了 TAB 又想强制用 YTtab 显示，把 display.force-own 改成 true。

两种显示同时开时会互相覆盖，建议只留一个。

## 命令与权限

| 命令 | 说明 | 权限 |
| --- | --- | --- |
| /yttab reload | 重载配置 | yttab.admin（默认 OP） |
| /yttab info | 查看所有占位符当前值 | yttab.use（默认所有人） |
| /yttab parse <文本> | 解析文本里的 %yttab_xxx% 占位符 | yttab.use |
| /yttab help | 显示帮助 | yttab.use |

命令别名：/ytt。

## 占位符

| 占位符 | 说明 |
| --- | --- |
| %yttab_tps_1% | 1 分钟 TPS |
| %yttab_mspt% | MSPT |
| %yttab_region_mspt% | 玩家所在区域的 MSPT |
| %yttab_region_tps% | 玩家所在区域的 TPS |
| %yttab_region_load% | 玩家所在区域的负载百分比 |
| %yttab_region_id% | 玩家所在区域的区域编号 |
| %yttab_ping% | 玩家延迟 |
| %yttab_online% | 在线人数 |
| %yttab_online_players_list% | 在线玩家列表 |
| %yttab_memory_used% | 已用内存（MB） |
| %yttab_memory_max% | 最大内存（MB） |
| %yttab_uptime% | 运行时长 |
| %yttab_date% | 当前日期 |
| %yttab_time% | 当前时间 |
| %yttab_world% | 玩家所在世界的显示名（在 世界名称.yml 配置） |
| %yttab_uuid% | 玩家 UUID |
| %yttab_welcome% | 欢迎语（config.yml 的 welcome-message） |
| %yttab_animation:动画名% | 播放 config.yml 里定义的动画 |

占位符里的文本都支持颜色代码（&a、&l、#RRGGBB）和 PlaceholderAPI 变量。

/yttab info 可以一次看到这些占位符的当前值，/yttab parse 用来排查某个文本为什么没解析。

## 配置文件

- config.yml：全中文注释，包含 debug、welcome-message、animations、display 四段。
- 世界名称.yml：配置 %yttab_world% 显示的世界名，支持颜色代码。
  插件启动时会自动生成；如果服务器里还留着旧的 world_display.yml，会自动改名迁移。

## 从源码构建

需要 JDK 21 和 Maven：

    mvn package

产物是 target/YTtab-Paper-Folia-1.21.1-26.3.jar。

## 已知说明

- 自带显示和 TAB 二选一，同时开会互相覆盖 Tab 列表。
- 区域占位符依赖 YTFolia 的 YTFoliaTab 接口；普通 Paper/Folia 上没有这个接口时返回空值，其他占位符不受影响。
- /yttab parse 的文本里如果含空格，建议用引号包起来。

更详细的中文说明见 使用说明.md。
