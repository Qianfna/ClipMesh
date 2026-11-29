# ClipMesh 管理后台

基于 Django Admin + Unfold 的独立管理服务。管理页面使用 Django 模板，所有静态依赖随镜像提供，无外部脚本CDN。

后台只通过独立HMAC签名接口调用Go中转管理功能，不直接读写原账号状态文件，不接收传输内容。管理员身份、会话与审计使用独立SQLite。普通应用用户无法访问管理功能。

源码：`config`配置、`console`业务、`templates/console`管理页面、`console/static`样式。依赖固定在 `requirements.txt`。

部署由 `deploy/cloud/compose.yaml` 管理，服务器镜像构建上下文是 `/data/clipmesh-cloud/admin-web`；本地开发不要在项目中新增另一套账号数据。`ADMIN_TESTING=1 python manage.py test console` 使用独立内存数据库。

管理操作：邀请码生成/撤销，用户启停、重设密码、退出全部/指定设备，以及只读操作审计。用户删除不作为默认功能，以免误删账号与设备关联。

使用和验证边界详见项目 `文档/网页管理后台-0.6.0.md`。
