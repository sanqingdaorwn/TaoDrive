package cn.taodrive;

import java.util.Locale;

/** One file belongs to exactly one backup switch. */
final class Groups {
    static final int PHOTO = 0, VIDEO = 1, AUDIO = 2, FOLDER = 3;
    static final int CAMERA = 0, MOVIE = 1, SCREEN = 2, CAPTURE = 3, DOWNLOAD = 4,
            OTHER_IMAGE = 5, OTHER_VIDEO = 6, MUSIC = 7, RECORDING = 8, SOUND = 9, CUSTOM = 10;
    static final int CUSTOM_BIT = 1 << CUSTOM;
    static final String[] TYPES = {"图片","视频","音频","文件"};
    static final String[] UNITS = {"张","段","首","个"};
    static final String[] LABELS = {"相机照片","相机视频","游戏与屏幕录制","手机截图","下载图片",
            "其他图片","其他视频","音乐","录音","其他音频","自定义目录"};
    static final int[] KIND = {PHOTO,VIDEO,VIDEO,PHOTO,PHOTO,PHOTO,VIDEO,AUDIO,AUDIO,AUDIO,FOLDER};
    static final int[] TINT = {0xff08796a,0xff5264b5,0xffb96329,0xff90618b};
    static final int[] PALE = {0xffdbf4eb,0xffe8ebff,0xffffebd8,0xfff7e8f2};

    static boolean has(String s, String... patterns) {
        for (String p : patterns) if (s.contains(p)) return true;
        return false;
    }
    static int classify(int kind, String path, String name) {
        String p = "/" + path.toLowerCase(Locale.ROOT).replace('\\','/') + "/";
        String n = name.toLowerCase(Locale.ROOT);
        boolean camera = has(p,"/camera/","/相机/","/相机胶卷/","/100andro/","/100media/");
        if (kind == PHOTO) {
            if (has(p,"screenshot","screen_shot","屏幕截图","截屏","截图") ||
                    n.startsWith("screenshot") || n.startsWith("截屏")) return CAPTURE;
            if (has(p,"/download/","/downloads/","/下载/")) return DOWNLOAD;
            return camera ? CAMERA : OTHER_IMAGE;
        }
        if (kind == VIDEO) {
            if (has(p,"screenrecord","screen_record","screen record","screen-record","screencap",
                    "screenshots","录屏","屏幕录制","屏幕录像","screen_recorder") ||
                    has(n,"screenrecord","screen_record","screen-record","screen record","录屏","屏幕录制")) return SCREEN;
            return camera ? MOVIE : OTHER_VIDEO;
        }
        if (kind == AUDIO) {
            if (has(p,"record","voice notes","/recorder/","录音","录制")) return RECORDING;
            if (has(p,"/music/","/音乐/")) return MUSIC;
            return SOUND;
        }
        return CUSTOM;
    }
    static boolean selected(int mask, int group) {return (mask & (1<<group)) != 0;}
    static String title(int mask) {
        StringBuilder b=new StringBuilder();
        for(int i=0;i<LABELS.length;i++) if(selected(mask,i)){
            if(b.length()>0)b.append("、");
            b.append(LABELS[i]);
        }
        return b.toString();
    }
    static int typeOf(String name) {
        int dot=name.lastIndexOf('.');
        String ext="|"+name.substring(dot+1).toLowerCase(Locale.ROOT)+"|";
        if("|jpg|jpeg|png|webp|heic|heif|gif|bmp|avif|dng|".contains(ext))return PHOTO;
        if("|mp4|mov|webm|mkv|m4v|3gp|avi|ts|".contains(ext))return VIDEO;
        if("|mp3|m4a|aac|wav|ogg|flac|opus|amr|wma|".contains(ext))return AUDIO;
        return FOLDER;
    }
}
