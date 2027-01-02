#define Ver "0.9.18"
[Setup]
AppId={{6933AB74-D258-4655-82C9-2406CF078418}
AppName=桃夭云盘
AppVersion={#Ver}
AppPublisher=TaoDrive
AppPublisherURL=https://github.com/sanqingdaorwn/TaoDrive
AppMutex=Local\TaoDrive_Windows_Client_09
DefaultDirName={localappdata}\Programs\TaoDrive
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=lowest
MinVersion=10.0
OutputDir=..\release
OutputBaseFilename=TaoClient-Setup-{#Ver}
SetupIconFile=..\client\TaoClient.ico
UninstallDisplayIcon={app}\TaoClient.exe
UninstallDisplayName=桃夭云盘（电脑客户端）
VersionInfoVersion={#Ver}.0
VersionInfoProductName=TaoDrive
VersionInfoDescription=桃夭云盘 Windows 客户端安装程序
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
DisableWelcomePage=no
CloseApplications=no
RestartApplications=no
SetupLogging=no
[Languages]
Name: "zhcn"; MessagesFile: "compiler:Languages\ChineseSimplified.isl"
[Messages]
WelcomeLabel1=安装桃夭云盘
WelcomeLabel2=将为当前 Windows 用户安装桃夭云盘 {#Ver}。%n%n安装后可以直接连接 NAS、在线播放视频、浏览归档、上传文件夹及接收更新。%n%n如已运行旧客户端，请在传输完成后先退出。安装不会移动现有文件或删除配对信息。
[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式"; GroupDescription: "快捷方式"
[Files]
Source: "..\release\TaoClient.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\release\video\*"; DestDir: "{app}\video"; Flags: ignoreversion recursesubdirs
[Icons]
Name: "{userprograms}\桃夭云盘"; Filename: "{app}\TaoClient.exe"; WorkingDir: "{app}"
Name: "{userdesktop}\桃夭云盘"; Filename: "{app}\TaoClient.exe"; WorkingDir: "{app}"; Tasks: desktopicon
[Run]
Filename: "{app}\TaoClient.exe"; Description: "打开桃夭云盘"; Flags: postinstall nowait skipifsilent
[Code]
function NextButtonClick(CurPageID: Integer): Boolean;
var
  Current: Int64;
  NewVersion: Int64;
begin
  Result := True;
  if CurPageID = wpReady then begin
    if GetPackedVersion(ExpandConstant('{app}\TaoClient.exe'), Current) then begin
      NewVersion := PackVersionComponents(0,9,18,0);
      if ComparePackedVersion(Current, NewVersion) > 0 then begin
        MsgBox('已安装较高版本，请保留当前程序。', mbError, MB_OK);
        Result := False;
      end;
    end;
  end;
end;