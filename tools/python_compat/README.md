# Python 原版对照数据生成

2026-11-05 jinjafuzz 补充：`generate_jinjafuzz_contracts.py` 对固定原版 llama_chat_format Jinja 模板渲染面做差分 fuzz，生成 3000 组对照（失败曲线 927→0 全部归零）。Java 入口为 jinjava 运行时 + `compat.python` 语义辅助（PyDeferredError、`isTests` 移植面）。数据位于 `src/test/resources/python-0.3.36-jinjafuzz-contracts.tsv`，元数据见 `docs/python-jinjafuzz-contracts.json`。详见根目录 `JINJA_FUZZ_PROGRESS.md`。

2026-11-03 init 批：`generate_init_contracts.py` 以 AST 提取 `Llama.__init__` 固定原版完整函数体（约 300 行）并在桩端口上执行，生成 21 组对照，核对 ExitStack 进入顺序、tensor_split/kv_override ctypes 数组、load_mode、参数默认值与初始化失败路径。Java 入口为 `PythonLlamaInit`。数据位于 `src/test/resources/python-0.3.36-init-contracts.tsv`，元数据见 `docs/python-init-contracts.json`。详见 [本轮记录](../../docs/PYTHON_INIT_COMPATIBILITY.md)。

2026-11-03 清零批：`generate_server_contracts.py` 新增 `LlamaProxy.load_llama_from_model_settings`（含嵌套 `chat_handler_with_kwargs`）与 `__main__.main` 的固定原版完整函数体执行（桩化 argparse/uvicorn/chat handler 工厂/Settings 端口），新增 21 组对照（loadmodel 14、servermain 7，共 102 组），核对十种 chat_format 分支、kv_overrides 解包、39 键 kwargs 顺序、chat_template_kwargs 门控与 cache 装配。`generate_llama_contracts.py` 新增 `__setstate__` 委托对照（共 376 组）。`generate_execution_contracts.py` 新增 preset 预置采样器对照（共 209 组）。llama_cpp_ext.py 5 项与 llava_cpp.py 7 项无函数体逻辑，经 `internal.LlamaExtBindings`/`LlavaLibrary` JNA 绑定（三候选符号名解析、llava.dll 可选加载），不产出对照数据。Java 入口为 `PythonLlamaProxy`/`PythonServerCli`。数据位于 `src/test/resources/python-0.3.36-server-contracts.tsv`，元数据见 `docs/python-server-contracts.json`。详见 [本轮记录](../../docs/PYTHON_SERVER_COMPATIBILITY.md)。

2026-11-02 server/app.py 端点批：`generate_server_contracts.py` 新增 6 项——create_app、prepare_request_resources、get_event_publisher、create_completion、create_embedding、create_chat_completion 的固定原版完整函数体执行（装饰器剥离、桩化 FastAPI/anyio/pydantic/双锁/send-channel 端口），新增 34 组对照（共 81 组），核对锁序、channel send/close 顺序、ESR/partial kwargs、断连与 interrupt 取消、min_tokens processor 合并及 config yaml/json 两分支。Java 入口为 `PythonServerApp`（新增 HttpException/CancelledError 与 Request/SendChannel/EndpointDeps/CreateAppDeps 端口）。数据位于 `src/test/resources/python-0.3.36-server-contracts.tsv`，元数据见 `docs/python-server-contracts.json`。详见 [本轮记录](../../docs/PYTHON_SERVER_COMPATIBILITY.md)。

2026-11-02 llamacpp 补充：`generate_llamacpp_contracts.py` 执行固定原版 `llama_cpp.py` 的 `_warn_deprecated` 与 34 个实体包装函数体（同名后者覆盖 ctypes 桩；含两个无同名 C 符号的 Python 端兼容包装 llama_set_adapter_lora/llama_apply_adapter_cvec，以及 20 个 llama_token_* 包装与 llama_sampler_init_grammar_lazy），在追踪委托端口上生成 46 组对照，核对 DeprecationWarning 原文、委托调用序列、单元素 ctypes 数组构造及 error/ignore 过滤器分支。Java 入口为 `PythonLlamaCpp` + `LlamaCppAccess` 端口；其余 125 项 ctypes 声明经 `internal.LlamaLibrary` JNA 同名绑定（含 `LlamaModelQuantizeParams`/`LlamaEmbd`/`LlamaSamplerI`/`LlamaPerfContextData`/`LlamaPerfSamplerData`/`LlamaOptParams` 结构与 `SetTensorDataCallback`/`AbortCallback` 回调；llama_cpp.py 已 256/256 清零）。`generate_all_contracts.py` 已接入；数据位于 `src/test/resources/python-0.3.36-llamacpp-contracts.tsv`，元数据见 `docs/python-llamacpp-contracts.json`。详见 [本轮记录](../../docs/PYTHON_LLAMACPP_COMPATIBILITY.md)。

2026-11-01 chatregistry 补充：`generate_chatregistry_contracts.py` 执行固定原版 `llama_cpp_ext` 装饰器、`llama_chat_format` 注册表/Protocol/静态方法与嵌套 handler、`server/app.py` 五个端点共 21 项，生成 14 组对照。Java 入口为 `PythonCtypesExt`/`PythonChatHandlerRegistry`/`PythonChatFormat`/`PythonJson`/`PythonServerApp`。`generate_all_contracts.py` 已接入；数据位于 `src/test/resources/python-0.3.36-chatregistry-contracts.tsv`，元数据见 `docs/python-chatregistry-contracts.json`。详见 [本轮记录](../../docs/PYTHON_CHATREGISTRY_COMPATIBILITY.md)。

2026-11-01 server 补充：`generate_server_contracts.py` 执行固定原版 `server/cli.py`（7 个 argparse 帮助函数）、`settings.set_dynamic_defaults`、`app.py` 模块级 6 项与 `model.py` LlamaProxy 6 项，生成 47 组对照。Java 入口为 `PythonServerCli`/`PythonServerSettings`/`PythonServerApp`/`PythonLlamaProxy`。`generate_all_contracts.py` 已接入；数据位于 `src/test/resources/python-0.3.36-server-contracts.tsv`，元数据见 `docs/python-server-contracts.json`。详见 [本轮记录](../../docs/PYTHON_SERVER_COMPATIBILITY.md)。

2026-11-01 helpers 补充：`generate_helpers_contracts.py` 执行固定原版 `_utils.py`（suppress_stdout_stderr、MetaSingleton/Singleton）、`llama_tokenizer.py` 的 BaseLlamaTokenizer/LlamaHFTokenizer、`llama_speculative.py` 与 `server/errors.py` 共 20 项完整函数体，生成 31 组对照。Java 入口为 `PythonSuppressStdoutStderr`/`PythonSingleton`/`PythonBaseLlamaTokenizer`/`PythonHfTokenizer`/`PythonDraftModel`/`PythonPromptLookupDecoding`/`PythonServerErrors`，ABC 检查共用 `PythonAbstract`。`generate_all_contracts.py` 已接入；数据位于 `src/test/resources/python-0.3.36-helpers-contracts.tsv`，元数据见 `docs/python-helpers-contracts.json`。详见 [本轮记录](../../docs/PYTHON_HELPERS_COMPATIBILITY.md)。

2026-10-30 lowlevel 补充：`generate_lowlevel_contracts.py` 执行固定原版 `_logger.py` 两个函数、`llama_cpp._warn_deprecated`、`llama.py` 的 ctx/model/__del__/free_lora_adapter 以及 `llama_tokenizer.from_ggml_file` 的完整函数体，在桩端口上生成 25 组对照，核对日志级别映射与门控、stderr 分写、warnings 过滤器/调用方模块、LoRA 释放时序和工厂 kwargs。`generate_cache_contracts.py` 同步新增 8 组 ABC 实例化/基类方法体场景。Java 入口为 `PythonLlamaLogger`、`PythonWarnings.deprecated`、`PythonLlamaTokenizer.fromGgmlFile`、`PythonLlama.ctx/model` 与 `PythonLlamaResource.free`。数据位于 `src/test/resources/python-0.3.36-lowlevel-contracts.tsv`，元数据见 `docs/python-lowlevel-contracts.json`。详见 [本轮记录](../../docs/PYTHON_LOWLEVEL_COMPATIBILITY.md)。

2026-10-30 internals 补充：`generate_internals_contracts.py` 执行固定原版 `_internals.py` 的 LlamaModel/LlamaContext/LlamaBatch/LlamaSampler 四个类完整函数体，在追踪原生端口上生成 17 组对照，核对调用顺序、固定缓冲区、tokenize 重试、detokenize BOS 首空格、metadata 扩容、decode 返回码、ExitStack 关闭顺序、批次字段写入与采样器链时序。Java 入口为 `PythonLlamaModel`/`PythonLlamaContext`/`PythonLlamaBatch`/`PythonInternalsSampler` + `PythonInternalsPort`，原生实现 `PythonNativeInternals`。`generate_all_contracts.py` 已接入；数据位于 `src/test/resources/python-0.3.36-internals-contracts.tsv`，元数据见 `docs/python-internals-contracts.json`。详见 [internals 迁移记录](../../docs/PYTHON_INTERNALS_COMPATIBILITY.md)。

2026-10-30 ctypes 补充：`generate_ctypes_contracts.py` 执行固定原版 `_ctypes_extensions.py` 全部 5 个定义项，在显式 os/sys/ctypes/pathlib 端口替身上生成 66 组对照，覆盖全部平台分支、环境变量写入、依赖加载、functools.wraps 属性复制与参数绑定报错原文；`byref` 对照使用真实 `ctypes.byref` 并核对实际指针偏移。Java 入口为 `PythonCtypesExtensions`，真实 OS 加载效果由 Host 端口承担。详见 [ctypes 迁移记录](../../docs/PYTHON_CTYPES_COMPATIBILITY.md)。

2026-10-29 缓存补充：`generate_cache_contracts.py` 执行固定原版 BaseLlamaCache/LlamaDiskCache 完整函数体，生成 114 组数据，其中 110 组使用显式磁盘存储替身核对控制流程、异常时序和 stderr 分片，4 组核对基础类容量与空前缀。实际 SQLite/pickle 行为继续验收。`generate_all_contracts.py` 已接入；数据位于被忽略的 `src/test/resources/python-0.3.36-cache-contracts.tsv`，元数据见 `docs/python-cache-contracts.json`。状态数据新增属性收集/求和异常优先顺序反例，总数为 739 组。详见 [缓存记录](../../docs/PYTHON_CACHE_COMPATIBILITY.md)。

2026-10-29 新增：generate_llama_defaults.py 从固定源码生成 Java 默认参数表；generate_services_contracts.py、generate_completion_contracts.py、generate_configuration_contracts.py 分别生成 235、140、74 组本地数据。generate_all_contracts.py 已接入四个脚本。数据仍放在被忽略的 src/test/resources，元数据为 docs/python-services-contracts.json、python-completion-contracts.json、python-configuration-contracts.json。

所有测试数据放在 `src/test/resources/`，该目录由 `.gitignore` 忽略。测试输入、预期结果和 Base64 内容只保留本地；生成脚本、来源摘要及样例数量可以提交。维护规则见根目录 `AGENTS.md`。

固定原版为 llama-cpp-python 0.3.36 / `1652066e0af45f2313b339670ef9555e8a54e545`。`--source-root` 指向包含原版 `llama_cpp/` 的目录；25 个文件均须通过 `docs/python-api-audit.json` 中的 SHA-256 / Git blob SHA-1 核验。本机已验证的源码目录为 `.tools/python-api-audit`。

生成环境：Anaconda CPython 3.13.9，NumPy 2.4.3。以下命令重建全部本地数据，随后按 Google Java Format 整理生成的模板常量和 Unicode 表：

```powershell
& E:/soft/Anaconda/python.exe tools/python_compat/generate_all_contracts.py --source-root .tools/python-api-audit
.\mvnw.cmd spotless:apply
.\mvnw.cmd verify
```

`generate_bridge_contracts.py` 生成错误/警告数据；`generate_chat_contracts.py` 生成静态聊天和 CPython repr 数据；`generate_state_contracts.py` 生成缓存、状态和处理器数据；`generate_llama_contracts.py` 生成首轮 8 项 Llama 状态访问、重置和 log-softmax 数据；`generate_tokenizer_contracts.py` 生成第二轮 8 项分词链路数据；`generate_execution_contracts.py` 生成求值、状态、采样和生成器执行数据。六组数据分别写入 `python-0.3.36-contracts.tsv`、`python-0.3.36-chat-contracts.tsv`、`python-0.3.36-state-contracts.tsv`、`python-0.3.36-llama-contracts.tsv`、`python-0.3.36-tokenizer-contracts.tsv`、`python-0.3.36-execution-contracts.tsv`。生成器执行原版函数体并保留来源核验，预期结果来源为 Python 原版。

单独恢复首轮状态数据：

```powershell
& E:/soft/Anaconda/python.exe tools/python_compat/generate_llama_contracts.py --source-root .tools/python-api-audit
.\mvnw.cmd "-Dtest=PythonLlamaContractTest" test
```

本轮生成器通过 AST 保留 8 项原版完整函数体，用显式测试替身记录内存查询/清理顺序。log-softmax 输入采用 NumPy single，比较绝对和相对 `4e-6` 容差，生成时屏蔽数值 RuntimeWarning。测试替身及警告范围见 [迁移记录](../../docs/PYTHON_LLAMA_COMPATIBILITY.md)。

`contract_wire.py` 定义聊天及状态数据共用的类型编码。各 `docs/python-*-contracts.json` 只保存来源、环境、计数和摘要。缓存和回调测试在一条数据中记录完整操作序列，便于核对顺序及发生错误后的状态。

更新函数映射后执行 `update_inventory.py` 同步 README 和机器清单。提交前执行 `git ls-files src/test/resources`，输出应为空；通过 `git check-ignore -v <测试数据路径>` 检查新增数据是否被忽略。

Python 仅用于维护阶段生成对照数据。Java 类库、打包产物及这些生成数据的 JUnit 验证均独立运行。

单独恢复第二轮分词数据：

```powershell
& E:/soft/Anaconda/python.exe tools/python_compat/generate_tokenizer_contracts.py --source-root .tools/python-api-audit
.\mvnw.cmd "-Dtest=PythonTokenizerContractTest" test
```

324 组对照与显式 codec 测试替身说明见 [分词迁移记录](../../docs/PYTHON_TOKENIZER_COMPATIBILITY.md)。原生集成测试复用其中由 Python 产生的 UTF-8 字节作为往返输入。

恢复第三轮执行数据并更新全文件映射：

```powershell
& E:/soft/Anaconda/python.exe tools/python_compat/generate_execution_contracts.py --source-root .tools/python-api-audit
& E:/soft/Anaconda/python.exe tools/python_compat/update_inventory.py
& E:/soft/Anaconda/python.exe tools/python_compat/map_llama_functions.py --source-root .tools/python-api-audit
.\mvnw.cmd "-Dtest=PythonExecutionContractTest" test
```

206 组对照比较执行结果、异常消息、错误后的状态和回调时序。map_llama_functions.py 校验 llama.py 的全部 49 个定义项、4 个嵌套函数与 23 处显式异常/警告站点，生成文档和 JSON；其中实现状态来自审计清单。全文件映射在更新 inventory 后生成，详见 [执行链路记录](../../docs/PYTHON_EXECUTION_COMPATIBILITY.md)。
- ：llama_chat_format.py 剩余 29 个重项（Jinja2/functionary 外层/Llava15/MTMD/chatml）固定源码契约，24 组用例 →  +
- ：llama_grammar.py 全部 29 项固定源码契约，16 组用例 →  + 
- ：mtmd_cpp.py 首批 30 项（29 项 ctypes 绑定经 internal.MtmdLibrary JNA + 弃用包装 mtmd_get_audio_bitrate）固定源码契约，2 组用例 →  + 
- ：mtmd_cpp.py 第二批 35 项（chunk/image_tokens/encode/batch/gen_audio/helper 绑定 + init_from_file/buf 实体包装）固定源码契约，4 组用例 →  + 
- ：mtmd_cpp.py 收尾 22 项（eval/decode/video/gen_audio helper/log_set 全为 JNA 绑定），文件 87/87 清零 → 
