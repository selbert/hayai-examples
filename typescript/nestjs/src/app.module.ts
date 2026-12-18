import { Module } from '@nestjs/common';
import { ExampleController } from './example.controller.js';
import { HayaiService, settingsFromEnv } from './hayai.service.js';

@Module({
  controllers: [ExampleController],
  providers: [
    { provide: HayaiService, useFactory: () => new HayaiService(settingsFromEnv()) },
  ],
})
export class AppModule {}
