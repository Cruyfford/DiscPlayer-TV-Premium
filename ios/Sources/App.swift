import SwiftUI
import UniformTypeIdentifiers
import AVFoundation
import AVKit
import ImageIO
import AudioToolbox

struct Manifest: Decodable {
    struct Episode: Decodable { let file: String; let name: String? }
    struct ButtonData: Decodable {
        let x: Double; let y: Double; let w: Double; let h: Double
        let action: String; let label: String?; let shape: String?; let radius: Double?; let outline: [[Double]]?
    }
    struct Page: Decodable { let image: String; let buttons: [ButtonData] }
    let format: String; let version: Int; let title: String
    let width: Int; let height: Int; let pages: [Page]; let episodes: [Episode]
    let cover: String?; let media: [String:String]?; let highlight: String?; let pressed: String?; let effect: String?; let button_sound: Bool?
}
struct Project: Identifiable {
    let root: URL; let data: Manifest
    var id: String { root.path }
    func file(_ relative: String?) -> URL? {
        guard let relative, !relative.isEmpty, !relative.hasPrefix("/"),
              !relative.split(separator:"/").contains("..") else { return nil }
        // Keep the original document-provider URL for I/O; use canonical paths only for containment.
        let url = root.appendingPathComponent(relative)
        let base = root.resolvingSymlinksInPath().standardizedFileURL.path
        let resolved = url.resolvingSymlinksInPath().standardizedFileURL.path
        guard resolved.hasPrefix(base + "/"), FileManager.default.fileExists(atPath:url.path) else { return nil }
        return url
    }
    var cover: URL? { file(data.cover) ?? file("cover.png") ?? file("cover.jpg") ?? file(data.pages.first?.image) }
    static func read(_ root: URL) -> Project? { try? load(root) }
    static func load(_ root: URL) throws -> Project {
        let u = root.appendingPathComponent("menu.json")
        let handle = try FileHandle(forReadingFrom:u)
        defer { try? handle.close() }
        let bytes = try handle.read(upToCount:2097153) ?? Data()
        guard (1...2097152).contains(bytes.count) else {throw ImportError("حجم menu.json غير صالح","Invalid menu.json size")}
        let m:Manifest
        do {m=try JSONDecoder().decode(Manifest.self,from:bytes)}
        catch {throw ImportError("تعذر قراءة menu.json: "+error.localizedDescription,"Cannot decode menu.json: "+error.localizedDescription)}
        guard m.format == "USB_MENU_HD", m.version == 1, m.width == 960, m.height == 540,
              (1...100).contains(m.pages.count), (1...99).contains(m.episodes.count)
        else {throw ImportError("صيغة مشروع USB HD غير مدعومة","Unsupported USB HD project format")}
        let p=Project(root:root,data:m)
        // Match Android: the project can be listed without eagerly opening every media file.
        // Missing media will be reported when the user tries to play it.
        guard m.pages.allSatisfy({ $0.buttons.count<=100 && !$0.image.isEmpty }) else {
            throw ImportError("بيانات القوائم غير صالحة","Invalid menu page data")
        }
        guard p.file(m.pages[0].image) != nil else {
            throw ImportError("صورة القائمة الرئيسية غير موجودة أو لا يمكن الوصول إليها: "+m.pages[0].image,"Main menu image is missing or inaccessible: "+m.pages[0].image)
        }
        return p
    }
    struct ImportError:LocalizedError {
        let ar:String;let en:String
        init(_ ar:String,_ en:String){self.ar=ar;self.en=en}
        var errorDescription:String?{tr(ar,en,UserDefaults.standard.string(forKey:"lang") ?? "ar")}
    }
}
final class Library: ObservableObject {
    @Published var projects:[Project] = []
    @Published var message = ""
    @Published var scanning = false
    @Published var importError:String?
    @Published var sourceName:String?
    @Published var sourceAvailable=false
    private var root:URL?
    private var scoped:URL?
    private var generation=0
    private let key="USBHD.selectedDrive"
    init(){
        let old=(UserDefaults.standard.array(forKey:"USBHD.roots") as? [Data])?.last
        if let saved=UserDefaults.standard.data(forKey:key) ?? old {
            var stale=false
            if let url=try? URL(resolvingBookmarkData:saved,options:[],relativeTo:nil,bookmarkDataIsStale:&stale){
                root=url;sourceName=url.lastPathComponent
                if url.startAccessingSecurityScopedResource(){scoped=url}
                if stale,let updated=try? url.bookmarkData(options:.minimalBookmark,includingResourceValuesForKeys:nil,relativeTo:nil){
                    UserDefaults.standard.set(updated,forKey:key)
                }
            }
        }
        refresh()
    }
    func add(_ url:URL){
        let granted=url.startAccessingSecurityScopedResource()
        let old=scoped
        scoped=granted ? url:nil
        root=url;sourceName=url.lastPathComponent
        if let data=try? url.bookmarkData(options:.minimalBookmark,includingResourceValuesForKeys:nil,relativeTo:nil){
            UserDefaults.standard.set(data,forKey:key)
        }else{UserDefaults.standard.removeObject(forKey:key)}
        old?.stopAccessingSecurityScopedResource()
        refresh(userSelected:true)
    }
    func refresh(userSelected:Bool=false){
        generation+=1;let ticket=generation
        scanning=true;message="";importError=nil
        let selected=root
        let lang=UserDefaults.standard.string(forKey:"lang") ?? "ar"
        let sources=selected.map{[$0]} ?? FileManager.default.urls(for:.documentDirectory,in:.userDomainMask)
        DispatchQueue.global(qos:.userInitiated).async{
            var found=[Project](),seen=Set<String>(),visits=0
            var firstError:String?,available=false
            let fm=FileManager.default
            func children(_ url:URL)throws->[URL]{
                // External Files providers may require coordinated access; use their original URLs.
                var output:[URL]?,readError:Error?,coordError:NSError?
                NSFileCoordinator(filePresenter:nil).coordinate(readingItemAt:url,options:.withoutChanges,error:&coordError){coordinated in
                    do{output=try fm.contentsOfDirectory(at:coordinated,includingPropertiesForKeys:[.isDirectoryKey],options:[.skipsHiddenFiles])}
                    catch{readError=error}
                }
                if let output{return output}
                do{return try fm.contentsOfDirectory(at:url,includingPropertiesForKeys:[.isDirectoryKey],options:[.skipsHiddenFiles])}
                catch{throw readError ?? coordError ?? error}
            }
            func scan(_ url:URL,_ depth:Int){
                guard visits<1500,found.count<120,depth<=4,
                    seen.insert(url.resolvingSymlinksInPath().standardizedFileURL.path).inserted else{return}
                visits+=1
                let entries:[URL]
                do{entries=try children(url);if depth==0{available=true}}
                catch{if firstError==nil{firstError=error.localizedDescription};return}
                if entries.contains(where:{$0.lastPathComponent.lowercased()=="menu.json"}){
                    do{found.append(try Project.load(url));return}
                    catch{if firstError==nil{firstError=error.localizedDescription}}
                }
                guard depth<4 else{return}
                for entry in entries.prefix(500){
                    if ["episodes","media","menus","video_ts","android","system volume information"].contains(entry.lastPathComponent.lowercased()){continue}
                    var isDir:ObjCBool=false
                    let directory=(try? entry.resourceValues(forKeys:[.isDirectoryKey]).isDirectory) ?? (fm.fileExists(atPath:entry.path,isDirectory:&isDir) && isDir.boolValue)
                    if directory{scan(entry,depth+1)}
                }
            }
            for source in sources{scan(source,0)}
            let sorted=found.sorted{$0.data.title.localizedStandardCompare($1.data.title) == .orderedAscending}
            let failure=firstError,isAvailable=available
            DispatchQueue.main.async{
                guard ticket==self.generation else{return}
                self.projects=sorted;self.scanning=false;self.sourceAvailable=selected != nil && isAvailable
                if selected != nil && !isAvailable{
                    self.message=tr("الفلاش غير متاح — أعد اختياره","USB unavailable — select it again",lang)
                }else if selected != nil && sorted.isEmpty{
                    self.message=tr("لم يتم العثور على قوائم USB HD","No USB HD menus found",lang)
                }
                if userSelected && sorted.isEmpty{
                    self.importError=failure ?? tr("لم يتم العثور على menu.json داخل الفلاش أو مجلداته.","No menu.json was found in the selected USB drive or its folders.",lang)
                }
            }
        }
    }
    deinit{scoped?.stopAccessingSecurityScopedResource()}
}
extension Color {
    init(rgb:UInt32){self.init(red:Double((rgb>>16)&255)/255,green:Double((rgb>>8)&255)/255,blue:Double(rgb&255)/255)}
    static func hex(_ s:String?,fallback:UInt32=0xffd62d)->Color {Color(rgb:UInt32((s ?? "").trimmingCharacters(in:CharacterSet(charactersIn:"#")),radix:16) ?? fallback)}
}
let bg = LinearGradient(colors:[Color(rgb:0x102849),Color(rgb:0x050c1d)],startPoint:.top,endPoint:.bottom)
func tr(_ ar:String,_ en:String,_ language:String)->String{language=="en" || (language=="system" && Locale.current.language.languageCode?.identifier != "ar") ? en:ar}
struct Chip: View {
    let icon:String;let label:String;var primary=false;let action:()->Void
    var body:some View {Button(action:action){Label(label,systemImage:icon).font(.system(size:15,weight:.semibold)).padding(.horizontal,13).padding(.vertical,11).background(LinearGradient(colors:primary ? [Color(rgb:0x167dc9),Color(rgb:0x104384)]:[Color(rgb:0x213e5d),Color(rgb:0x10233d)],startPoint:.top,endPoint:.bottom)).clipShape(RoundedRectangle(cornerRadius:12)).overlay(RoundedRectangle(cornerRadius:12).stroke(Color(rgb:0x42658d),lineWidth:1))}.buttonStyle(.plain)}
}
struct Cover:View {
    let project:Project;let lang:String
    var body:some View {
        VStack(spacing:0){
            GeometryReader{g in
                ZStack{
                    Color(rgb:0x102344)
                    if let u=project.cover,let image=UIImage(contentsOfFile:u.path){
                        Image(uiImage:image).resizable().aspectRatio(contentMode:image.size.width>=image.size.height*1.35 ? .fill:.fit).frame(width:g.size.width,height:g.size.height).clipped()
                    }else{Image(systemName:"folder").font(.system(size:40)).foregroundStyle(Color(rgb:0x88bbef))}
                }
            }.aspectRatio(1.9,contentMode:.fit)
            HStack(spacing:8){
                Image(systemName:"folder").foregroundStyle(Color(rgb:0xb7d9ff))
                VStack(alignment:.leading,spacing:3){
                    Text(project.data.title).font(.headline).lineLimit(1)
                    Text("USB HD • \(project.data.episodes.count) "+tr("فيديو","videos",lang)).font(.caption).foregroundStyle(Color(rgb:0xa9c8eb))
                };Spacer();Image(systemName:"play.circle").font(.title2)
            }.padding(10).background(LinearGradient(colors:[Color(rgb:0x28456a),Color(rgb:0x10233d)],startPoint:.top,endPoint:.bottom))
        }.clipShape(RoundedRectangle(cornerRadius:13)).overlay(RoundedRectangle(cornerRadius:13).stroke(Color(rgb:0x3b6493),lineWidth:2))
    }
}
@main struct USBHDLibraryApp:App {
    @StateObject var library=Library()
    var body:some Scene {WindowGroup{Home(library:library).preferredColorScheme(.dark)}}
}
struct Home:View {
    @ObservedObject var library:Library
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("lang") var lang="ar"
    @State private var importing=false
    @State private var settings=false
    @State private var selected:Project?
    var body:some View {
        GeometryReader{g in
            VStack(alignment:.leading,spacing:12){
                HStack{
                    Image(systemName:"externaldrive.connected.to.line.below").font(.title).padding(10).background(Color(rgb:0x2465ab)).clipShape(RoundedRectangle(cornerRadius:14))
                    VStack(alignment:.leading){Text(tr("مكتبة USB HD","USB HD Library",lang)).font(.title2.bold());Text(tr("USB HD Library","Your movies & anime",lang)).font(.caption).foregroundStyle(Color(rgb:0x9bbce2))}
                    Spacer()
                }
                HStack{
                    Chip(icon:"gearshape",label:tr("الإعدادات","Settings",lang),primary:true){settings=true}
                    Chip(icon:"arrow.clockwise",label:tr("تحديث","Refresh",lang)){library.refresh()}
                    Chip(icon:"folder",label:tr("اختيار الفلاش","Select USB",lang)){importing=true}
                    Spacer(minLength:0)
                }.lineLimit(1).minimumScaleFactor(0.7)
                ScrollView{
                    if library.projects.isEmpty{
                        VStack(spacing:12){
                            Image(systemName:"externaldrive").font(.largeTitle)
                            Text(library.scanning ? tr("جارٍ البحث…","Scanning…",lang):tr("لا توجد قوائم USB HD","No USB HD menus",lang)).font(.headline)
                            Text(tr("اختر الفلاش كاملاً من المواقع في تطبيق الملفات، وستظهر الأغلفة تلقائياً.","Select the entire USB drive in Files locations to display all covers.",lang)).font(.subheadline).foregroundStyle(.secondary)
                        }.frame(maxWidth:.infinity).padding(.top,40)
                    }
                    LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:14),count:g.size.width>=760 ? 3:g.size.width>=400 ? 2:1),spacing:14){
                        ForEach(library.projects){project in Button{selected=project}label:{Cover(project:project,lang:lang)}.buttonStyle(.plain)}
                    }.padding(3)
                }
                HStack{
                    if let source=library.sourceName {Text(source).font(.caption).lineLimit(1)}
                    Spacer()
                    Text(library.scanning ? tr("جارٍ الفحص…","Scanning…",lang):library.message.isEmpty ? (library.sourceAvailable ? "●  USB  •  ":"USB HD  •  ")+"\(library.projects.count) "+tr("قائمة","menus",lang):library.message).font(.caption).padding(8).background(Color(rgb:0x173353)).clipShape(RoundedRectangle(cornerRadius:12))
                }
            }.padding(20).frame(maxWidth:.infinity,maxHeight:.infinity).background(bg)
        }.environment(\.layoutDirection,tr("ar","en",lang)=="ar" ? .rightToLeft:.leftToRight)
        .fileImporter(isPresented:$importing,allowedContentTypes:[.folder],allowsMultipleSelection:false){result in
            switch result{case .success(let urls):if let u=urls.first{library.add(u)}
            case .failure(let error):library.importError=error.localizedDescription}
        }
        .onChange(of:scenePhase){phase in
            if phase == .active && !importing && selected==nil && !library.scanning{library.refresh()}
        }
        .alert(tr("تعذر فتح المشروع","Unable to open project",lang),isPresented:Binding(get:{library.importError != nil},set:{if !$0{library.importError=nil}})){
            Button("OK"){library.importError=nil}
        }message:{Text(library.importError ?? "")}
        .sheet(isPresented:$settings){SettingsView()}
        .fullScreenCover(item:$selected){p in MenuScreen(project:p)}
    }
}
struct SettingsView:View {
    @Environment(\.dismiss) var dismiss
    @AppStorage("lang") var lang="ar"
    @AppStorage("delay") var delay=0
    @AppStorage("autoNext") var autoNext=true
    @AppStorage("resume") var resume=true
    @AppStorage("preferredSubs") var preferredSubs="ar"
    @AppStorage("preferredAudio") var preferredAudio="original"
    var body:some View {
        NavigationStack {
            Form {
                Section(tr("الواجهة","Interface",lang)){
                    Picker("لغة البرنامج · App language",selection:$lang){Text("العربية").tag("ar");Text("English").tag("en");Text("System").tag("system")}
                }
                Section(tr("التشغيل","Playback",lang)){
                    Toggle(tr("تشغيل الحلقة التالية تلقائياً","Auto-play next episode",lang),isOn:$autoNext)
                    Toggle(tr("المتابعة من آخر موضع","Resume playback",lang),isOn:$resume)
                    Picker(tr("لغة الترجمة","Subtitle language",lang),selection:$preferredSubs){Text(tr("العربية","Arabic",lang)).tag("ar");Text("English").tag("en");Text(tr("إيقاف","Off",lang)).tag("off")}
                    Picker(tr("لغة الصوت","Preferred audio",lang),selection:$preferredAudio){Text(tr("الأصلية","Original",lang)).tag("original");Text(tr("العربية","Arabic",lang)).tag("ar")}
                    Stepper(tr("توقيت الترجمة","Subtitle delay",lang)+"  \(delay) ms",value:$delay,in:-600000...600000,step:100)
                    Button(tr("إعادة التوقيت","Reset timing",lang)){delay=0}
                }
                Section(tr("حول البرنامج","About",lang)){Text("USB HD Library · CRUYFFORD")}
            }.scrollContentBackground(.hidden).background(bg).navigationTitle(tr("الإعدادات","Settings",lang)).toolbar{ToolbarItem(placement:.confirmationAction){Button(tr("تم","Done",lang)){dismiss()}}}
        }
    }
}
struct FocusOutline:Shape {
    let b:Manifest.ButtonData
    func path(in r:CGRect)->Path{
        if let points=b.outline,points.count>=3,points.count<=512,points.allSatisfy({$0.count==2 && $0[0].isFinite && $0[1].isFinite}){
            var p=Path();for (i,v) in points.enumerated(){let q=CGPoint(x:(v[0]-b.x)/b.w*r.width,y:(v[1]-b.y)/b.h*r.height);if i==0{p.move(to:q)}else{p.addLine(to:q)}};p.closeSubpath();return p
        }
        if b.shape=="circle"{return Path(ellipseIn:r)}
        if b.shape=="diamond"{var p=Path();p.move(to:CGPoint(x:r.midX,y:r.minY));p.addLine(to:CGPoint(x:r.maxX,y:r.midY));p.addLine(to:CGPoint(x:r.midX,y:r.maxY));p.addLine(to:CGPoint(x:r.minX,y:r.midY));p.closeSubpath();return p}
        return Path(roundedRect:r,cornerRadius:b.shape=="pill" ? r.height/2:CGFloat(b.radius ?? 8)*r.height/b.h)
    }
}
struct MotionView:UIViewRepresentable {
    let url:URL
    final class Coordinator {var player:AVQueuePlayer?;var loop:AVPlayerLooper?}
    func makeCoordinator()->Coordinator{Coordinator()}
    func makeUIView(context:Context)->UIView{
        let view=VideoSurface()
        let player=AVQueuePlayer();player.isMuted=true
        context.coordinator.player=player;context.coordinator.loop=AVPlayerLooper(player:player,templateItem:AVPlayerItem(url:url))
        view.layerPlayer.player=player;view.layerPlayer.videoGravity = .resize;player.play();return view
    }
    func updateUIView(_ view:UIView,context:Context){}
    static func dismantleUIView(_ view:UIView,coordinator:Coordinator){coordinator.player?.pause();coordinator.loop=nil}
    final class VideoSurface:UIView{override class var layerClass:AnyClass{AVPlayerLayer.self};var layerPlayer:AVPlayerLayer{layer as! AVPlayerLayer}}
}
struct AnimatedGIF:UIViewRepresentable {
    let url:URL
    func makeUIView(context:Context)->UIImageView{
        let v=UIImageView();v.contentMode = .scaleToFill;v.clipsToBounds=true
        if let src=CGImageSourceCreateWithURL(url as CFURL,nil){
            let count=min(CGImageSourceGetCount(src),240)
            var frames:[UIImage]=[]
            for i in 0..<count{if let cg=CGImageSourceCreateImageAtIndex(src,i,nil){frames.append(UIImage(cgImage:cg))}}
            v.image=UIImage.animatedImage(with:frames,duration:Double(frames.count)*0.1)
        };return v
    }
    func updateUIView(_ view:UIImageView,context:Context){}
}
struct PlayRequest:Identifiable {let id=UUID();let files:[URL];let all:Bool}
struct MenuScreen:View {
    let project:Project
    @Environment(\.dismiss) var dismiss
    @State private var page=0
    @State private var stack=[Int]()
    @State private var focused=0
    @State private var playback:PlayRequest?
    @State private var audio:AVAudioPlayer?
    @State private var introPlayed=false
    @State private var pulse=false
    @State private var missingFile:String?
    var body:some View {
        GeometryReader{g in
            let scale=min(g.size.width/960,g.size.height/540)
            let w=960*scale,h=540*scale
            ZStack{
                Color.black
                ZStack(alignment:.topLeading){
                    if playback==nil,let motion=project.file(project.data.media?["motion"]){
                        if motion.pathExtension.lowercased()=="gif"{AnimatedGIF(url:motion).frame(width:w,height:h)}
                        else{MotionView(url:motion).frame(width:w,height:h)}
                    }
                    if let url=project.file(project.data.pages[page].image),let img=UIImage(contentsOfFile:url.path){Image(uiImage:img).resizable().frame(width:w,height:h)}
                    ForEach(Array(project.data.pages[page].buttons.enumerated()),id:\.offset){i,b in
                        Button{focused=i;activate(b)}label:{
                            ZStack{
                                Rectangle().fill(Color.clear).contentShape(Rectangle())
                                if i==focused {FocusOutline(b:b).stroke(Color.hex(project.data.highlight),lineWidth:4*scale).shadow(color:Color.hex(project.data.highlight).opacity(pulse ? 0.9:0.3),radius:project.data.effect=="none" ? 0:6*scale)}
                            }
                        }.buttonStyle(.plain).accessibilityLabel(b.label ?? b.action).frame(width:b.w*scale,height:b.h*scale).position(x:(b.x+b.w/2)*scale,y:(b.y+b.h/2)*scale)
                    }
                }.frame(width:w,height:h).clipped()
            }.frame(maxWidth:.infinity,maxHeight:.infinity)
            .overlay(alignment:.topLeading){Button{back()}label:{Image(systemName:"chevron.backward").font(.headline).padding(11).background(.black.opacity(0.65)).clipShape(Circle())}.padding(9)}
        }.ignoresSafeArea().environment(\.layoutDirection,.leftToRight)
        .onAppear{
            startMusic()
            withAnimation(.easeInOut(duration:0.6).repeatForever(autoreverses:true)){pulse=true}
            if !introPlayed{introPlayed=true;if let url=project.file(project.data.media?["intro"]){playback=PlayRequest(files:[url],all:false)}}
        }
        .onDisappear{audio?.stop()}
        .alert("USB HD",isPresented:Binding(get:{missingFile != nil},set:{if !$0{missingFile=nil}})){
            Button("OK"){missingFile=nil}
        }message:{Text(missingFile ?? "")}
        .fullScreenCover(item:$playback,onDismiss:{startMusic()}){request in VideoScreen(request:request).onAppear{audio?.pause()}}
    }
    func startMusic(){if let audio{audio.play();return};if let u=project.file(project.data.media?["music"]){audio=try? AVAudioPlayer(contentsOf:u);audio?.numberOfLoops = -1;audio?.play()}}
    func back(){if let p=stack.popLast(){page=p;focused=0}else if page != 0{page=0;focused=0}else{dismiss()}}
    func activate(_ b:Manifest.ButtonData){
        if project.data.button_sound==true{AudioServicesPlaySystemSound(1104)}
        let a=b.action
        if a=="all"{
            let files=project.data.episodes.compactMap{project.file($0.file)}
            if files.count != project.data.episodes.count {missingFile=tr("بعض ملفات الحلقات غير موجودة أو تعذر الوصول إليها.","Some episode files are missing or inaccessible.",UserDefaults.standard.string(forKey:"lang") ?? "ar");return}
            playback=PlayRequest(files:files,all:true)
        }
        else if let n=Int(a.split(separator:":").last ?? ""),n>0{
            if a.hasPrefix("menu:"),n<=project.data.pages.count {if n==1{stack=[]}else{stack.append(page)};page=n-1;focused=0}
            if a.hasPrefix("episode:"),n<=project.data.episodes.count{
                if let u=project.file(project.data.episodes[n-1].file){playback=PlayRequest(files:[u],all:false)}
                else{missingFile=project.data.episodes[n-1].file}
            }
        }
    }
}
struct VLCView:UIViewRepresentable {
    let player:USBPlayer
    func makeUIView(context:Context)->UIView{player.surface}
    func updateUIView(_ view:UIView,context:Context){}
}
struct VideoScreen:View {
    let request:PlayRequest
    @Environment(\.dismiss) var dismiss
    @AppStorage("lang") var lang="ar"
    @AppStorage("delay") var delay=0
    @AppStorage("autoNext") var autoNext=true
    @AppStorage("resume") var resume=true
    @AppStorage("preferredSubs") var preferredSubs="ar"
    @AppStorage("preferredAudio") var preferredAudio="original"
    @State private var player=USBPlayer()
    @State private var index=0
    @State private var position=0.0
    @State private var playing=true
    @State private var controls=true
    @State private var tracks=false
    @State private var initialized=false
    @State private var restored=false
    @State private var ticks=0
    let timer=Timer.publish(every:0.5,on:.main,in:.common).autoconnect()
    var body:some View {
        ZStack{
            Color.black.ignoresSafeArea()
            VLCView(player:player).ignoresSafeArea().onTapGesture{controls.toggle()}
            if controls{
                VStack{
                    HStack{
                        Button{dismiss()}label:{Image(systemName:"chevron.backward").font(.title2)}
                        Spacer();Text(request.files.indices.contains(index) ? request.files[index].deletingPathExtension().lastPathComponent:"").lineLimit(1);Spacer()
                        Button{tracks=true}label:{Image(systemName:"gearshape").font(.title2)}
                    }.padding(14).background(.black.opacity(0.65))
                    Spacer()
                    HStack(spacing:28){
                        Button{player.seek(Float(max(0,position-0.02)))}label:{Image(systemName:"gobackward.10")}
                        Button{player.toggle()}label:{Image(systemName:playing ? "pause.circle.fill":"play.circle.fill").font(.system(size:52))}
                        Button{player.seek(Float(min(1,position+0.02)))}label:{Image(systemName:"goforward.10")}
                    }.font(.title2)
                    Slider(value:$position,in:0...1,onEditingChanged:{editing in if !editing{player.seek(Float(position))}})
                    HStack{Text(tr("توقيت الترجمة","Subtitle timing",lang)+" \(delay) ms");Spacer();if index+1<request.files.count{Button(tr("التالي","Next",lang)){advance()}}}
                }.padding(18).background(LinearGradient(colors:[.black.opacity(0.6),.clear,.black.opacity(0.7)],startPoint:.top,endPoint:.bottom))
            }
        }.onAppear{if !initialized{initialized=true;load()}}
        .onDisappear{save();player.stop()}
        .onReceive(timer){_ in
            playing=player.playing
            if playing && !restored{
                ticks+=1
                if ticks>=3 {
                    if resume,let p=UserDefaults.standard.object(forKey:key) as? Double,p>0,p<0.95{player.seek(Float(p))}
                    let subs=player.subtitles
                    if preferredSubs=="off",!subs.isEmpty{player.subtitle(0)}
                    else if let i=subs.firstIndex(where:{matches($0,preferredSubs)}){player.subtitle(i)}
                    if preferredAudio=="ar",let i=player.audio.firstIndex(where:{matches($0,"ar")}){player.audioTrack(i)}
                    restored=true
                }
            }
            position=Double(player.progress)
            if restored && playing{save()}
        }
        .sheet(isPresented:$tracks){
            NavigationStack{
                Form{
                    Section(tr("توقيت الترجمة","Subtitle timing",lang)){
                        ForEach([-10000,-1000,-100,100,1000,10000],id:\.self){n in Button("\(n>0 ? "+":"")\(n) ms"){delay=max(-600000,min(600000,delay+n));player.delayMS(delay)}}
                        Text("\(delay) ms")
                        Button(tr("إعادة الضبط","Reset",lang)){delay=0;player.delayMS(0)}
                    }
                    Section(tr("الترجمة","Subtitles",lang)){ForEach(Array(player.subtitles.enumerated()),id:\.offset){i,s in Button(s){player.subtitle(i)}}}
                    Section(tr("الصوت","Audio",lang)){ForEach(Array(player.audio.enumerated()),id:\.offset){i,s in Button(s){player.audioTrack(i)}}}
                }.navigationTitle(tr("الإعدادات","Settings",lang)).toolbar{ToolbarItem(placement:.confirmationAction){Button(tr("تم","Done",lang)){tracks=false}}}
            }
        }
    }
    var key:String{"resume:"+request.files[index].path}
    func save(){if request.files.indices.contains(index),restored,position.isFinite{UserDefaults.standard.set(position,forKey:key)}}
    func matches(_ s:String,_ lang:String)->Bool{let t=s.lowercased();return lang=="ar" ? (t.contains("arab") || t.contains("عرب") || t.contains("[ara]")):(t.contains("english") || t.contains("[eng]"))}
    func load(){
        guard request.files.indices.contains(index)else{dismiss();return}
        restored=false;ticks=0;position=0
        player.onEnd={UserDefaults.standard.removeObject(forKey:key);if request.all || autoNext{advance()}else{dismiss()}}
        player.load(url:request.files[index],delay:delay)
    }
    func advance(){if index+1<request.files.count{index+=1;load()}else{dismiss()}}
}
